package com.comsince.github.core;

import com.comsince.github.core.callback.CompletedCallback;
import com.comsince.github.core.callback.DataCallback;
import com.comsince.github.core.callback.WritableCallback;
import com.comsince.github.core.utils.Allocator;
import com.comsince.github.logger.LoggerFactory;
import com.comsince.github.logger.Log;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class AsyncNetworkSocket implements AsyncSocket {

    Log log = LoggerFactory.getLogger(AsyncNetworkSocket.class);

    AsyncNetworkSocket() {
    }

    @Override
    public void end() {
        mChannel.shutdownOutput();
    }

    public boolean isChunked() {
        return mChannel.isChunked();
    }

    InetSocketAddress socketAddress;
    void attach(SocketChannel channel, InetSocketAddress socketAddress) throws IOException {
        this.socketAddress = socketAddress;
        allocator = new Allocator();
        mChannel = new SocketChannelWrapper(channel);
    }
    
    void attach(DatagramChannel channel) throws IOException {
        mChannel = new DatagramChannelWrapper(channel);
        // keep udp at roughly the mtu, which is 1540 or something
        // letting it grow freaks out nio apparently.
        allocator = new Allocator(8192);
    }
    
    ChannelWrapper getChannel() {
        return mChannel;
    }

    /**
     * 准备数据写入
     * */
    public void onDataWritable() {
        if (!mChannel.isChunked()) {
            // turn write off
            mKey.interestOps(~SelectionKey.OP_WRITE & mKey.interestOps());
        }
        // 先把发送队列里积压的数据写出去，flushWriteQueue 会在没写完时重新打开 OP_WRITE
        flushWriteQueue();
        if (mWriteableHandler != null)
            mWriteableHandler.onWriteable();
    }

    private ChannelWrapper mChannel;
    private SelectionKey mKey;
    private AsyncServer mServer;
    
    void setup(AsyncServer server, SelectionKey key) {
        mServer = server;
        mKey = key;
    }
    
    /**
     * 一次待发送的写请求：data 是这一帧剩余未写出的数据，callback 在整帧写完或失败时回调一次
     */
    private static class PendingWrite {
        final ByteBufferList data;
        final CompletedCallback callback;

        PendingWrite(ByteBufferList data, CompletedCallback callback) {
            this.data = data;
            this.callback = callback;
        }
    }

    /**
     * 发送队列。所有写请求按调用顺序排队，在 selector 线程上逐个写出：
     * 一帧没写完（发送缓冲区满）就停下等 OP_WRITE，后面的帧不会插队，也不会把前一帧的剩余数据弄丢。
     * 访问需持有队列自身的锁（closeInternal 可能在其他线程调用）。
     */
    private final ArrayDeque<PendingWrite> writeQueue = new ArrayDeque<PendingWrite>();

    @Override
    public void write(final ByteBufferList list) {
        write(list, null);
    }

    /**
     * 把 list 中的全部数据放入发送队列（调用后 list 被清空，调用方不应再使用其中的数据）。
     * 不阻塞调用线程；整帧写完后以 null 回调 callback，连接已断或写异常时以异常回调。
     */
    public void write(final ByteBufferList list, final CompletedCallback callback) {
        final ByteBufferList data = new ByteBufferList();
        list.get(data);
        if (data.remaining() == 0) {
            if (callback != null)
                callback.onCompleted(null);
            return;
        }
        synchronized (writeQueue) {
            writeQueue.add(new PendingWrite(data, callback));
        }
        if (mServer.getAffinity() != Thread.currentThread()) {
            // 只投递不等待：selector 线程卡住时不能把发送线程一起拖死
            mServer.post(new Runnable() {
                @Override
                public void run() {
                    flushWriteQueue();
                }
            });
            return;
        }
        flushWriteQueue();
    }

    /**
     * 在 selector 线程上按顺序写出发送队列，直到队列为空或发送缓冲区写满。
     */
    private void flushWriteQueue() {
        List<PendingWrite> completed = null;
        List<PendingWrite> failed = null;
        IOException error = null;
        boolean writeException = false;
        synchronized (writeQueue) {
            if (writeQueue.isEmpty())
                return;
            if (!mChannel.isConnected() || mKey == null || !mKey.isValid()) {
                error = new IOException("socket not connected, drop " + writeQueue.size() + " pending write");
                failed = new ArrayList<PendingWrite>(writeQueue);
                writeQueue.clear();
            } else {
                try {
                    while (!writeQueue.isEmpty()) {
                        PendingWrite head = writeQueue.peek();
                        int before = head.data.remaining();
                        ByteBuffer[] arr = head.data.getAllArray();
                        long writeLength = mChannel.write(arr);
                        head.data.addAll(arr);
                        log.i("total send count=" + before + " write length result=" + writeLength + " queue size=" + writeQueue.size());
                        mServer.onDataSent(before - head.data.remaining());
                        if (head.data.remaining() > 0) {
                            // 发送缓冲区满，等 OP_WRITE 再继续写这一帧
                            mKey.interestOps(SelectionKey.OP_WRITE | mKey.interestOps());
                            log.i("handleRemaining start set write interestOps=" + mKey.interestOps() + " remaining=" + head.data.remaining());
                            break;
                        }
                        writeQueue.poll();
                        if (head.callback != null) {
                            if (completed == null)
                                completed = new ArrayList<PendingWrite>();
                            completed.add(head);
                        }
                    }
                    if (writeQueue.isEmpty()) {
                        mKey.interestOps(~SelectionKey.OP_WRITE & mKey.interestOps());
                    }
                } catch (Exception e) {
                    log.i("write message exception " + e.getMessage());
                    error = e instanceof IOException ? (IOException) e : new IOException(e);
                    writeException = true;
                    failed = new ArrayList<PendingWrite>(writeQueue);
                    writeQueue.clear();
                }
            }
        }
        // 回调放在锁外执行
        if (completed != null) {
            for (PendingWrite w : completed)
                w.callback.onCompleted(null);
        }
        if (failed != null) {
            notifyWriteFailed(failed, error);
        }
        if (writeException) {
            // 写异常说明连接已不可用，关闭并上报，由上层重连
            closeInternal();
            reportEndPending(error);
            reportClose(error);
        }
    }

    private void notifyWriteFailed(List<PendingWrite> failed, Exception e) {
        for (PendingWrite w : failed) {
            if (w.callback != null)
                w.callback.onCompleted(e);
        }
    }

    /**
     * 连接关闭时，队列中尚未写出的数据全部以失败回调
     */
    private void failPendingWrites() {
        List<PendingWrite> failed;
        synchronized (writeQueue) {
            if (writeQueue.isEmpty())
                return;
            failed = new ArrayList<PendingWrite>(writeQueue);
            writeQueue.clear();
        }
        notifyWriteFailed(failed, new IOException("socket closed, drop " + failed.size() + " pending write"));
    }

    private ByteBufferList pending = new ByteBufferList();

    Allocator allocator;

    /**
     * 接收对端数据
     * */
    int onReadable() {
        spitPending();
        // even if the socket is paused,
        // it may end up getting a queued readable event if it is
        // already in the selector's ready queue.
        if (mPaused)
            return 0;
        int total = 0;
        try {
            boolean closed = false;

//            ByteBufferList.obtainArray(buffers, Math.min(Math.max(mToAlloc, 2 << 11), maxAlloc));
            ByteBuffer b = allocator.allocate();
            // keep track of the max mount read during this read cycle
            // so we can be quicker about allocations during the next
            // time this socket reads.
            long read = mChannel.read(b);
            log.i("read length="+read);
            if (read < 0) {
                closeInternal();
                closed = true;
            }
            else {
                total += read;
            }
            if (read > 0) {
                allocator.track(read);
                b.flip();
//                for (int i = 0; i < buffers.length; i++) {
//                    ByteBuffer b = buffers[i];
//                    buffers[i] = null;
//                    b.flip();
//                    pending.add(b);
//                }
                pending.add(b);
                log.i("read pending data length="+pending.remaining()+" isPause="+isPaused()+" getDataCallback="+getDataCallback());
                Util.emitAllData(this, pending);
            }
            else {
                ByteBufferList.reclaim(b);
            }

            if (closed) {
                reportEndPending(null);
                reportClose(null);
            }
        }
        catch (Exception e) {
            closeInternal();
            reportEndPending(e);
            reportClose(e);
        }
        
        return total;
    }
    
    boolean closeReported;
    protected void reportClose(Exception e) {
        if (closeReported)
            return;
        closeReported = true;
        if (mClosedHander != null) {
            mClosedHander.onCompleted(e);
            mClosedHander = null;
        }
    }

    @Override
    public void close() {
        closeInternal();
        reportClose(null);
    }

    public void closeInternal() {
        mKey.cancel();
        try {
            mChannel.close();
            log.i("close channel "+mChannel);
        }
        catch (IOException e) {
        }
        failPendingWrites();
    }

    WritableCallback mWriteableHandler;
    @Override
    public void setWriteableCallback(WritableCallback handler) {
        mWriteableHandler = handler;        
    }

    DataCallback mDataHandler;
    @Override
    public void setDataCallback(DataCallback callback) {
        mDataHandler = callback;
    }

    @Override
    public DataCallback getDataCallback() {
        return mDataHandler;
    }

    CompletedCallback mClosedHander;
    @Override
    public void setClosedCallback(CompletedCallback handler) {
        mClosedHander = handler;       
    }

    @Override
    public CompletedCallback getClosedCallback() {
        return mClosedHander;
    }

    @Override
    public WritableCallback getWriteableCallback() {
        return mWriteableHandler;
    }

    void reportEnd(Exception e) {
        if (mEndReported)
            return;
        mEndReported = true;
        if (mCompletedCallback != null)
            mCompletedCallback.onCompleted(e);
        else if (e != null) {
            log.e("NIO", "Unhandled exception", e);
        }
    }
    boolean mEndReported;
    Exception mPendingEndException;
    void reportEndPending(Exception e) {
        if (pending.hasRemaining()) {
            mPendingEndException = e;
            return;
        }
        reportEnd(e);
    }
    
    private CompletedCallback mCompletedCallback;
    @Override
    public void setEndCallback(CompletedCallback callback) {
        mCompletedCallback = callback;
    }

    @Override
    public CompletedCallback getEndCallback() {
        return mCompletedCallback;
    }

    @Override
    public boolean isOpen() {
        return mChannel.isConnected() && mKey.isValid();
    }
    
    boolean mPaused = false;
    @Override
    public void pause() {
        if (mServer.getAffinity() != Thread.currentThread()) {
            mServer.run(new Runnable() {
                @Override
                public void run() {
                    pause();
                }
            });
            return;
        }
        
        if (mPaused)
            return;

        mPaused = true;
        try {
            mKey.interestOps(~SelectionKey.OP_READ & mKey.interestOps());
        }
        catch (Exception ex) {
        }
    }
    
    private void spitPending() {
        if (pending.hasRemaining()) {
            Util.emitAllData(this, pending);
        }
    }
    
    @Override
    public void resume() {
        if (mServer.getAffinity() != Thread.currentThread()) {
            mServer.run(new Runnable() {
                @Override
                public void run() {
                    resume();
                }
            });
            return;
        }
        
        if (!mPaused)
            return;
        mPaused = false;
        try {
            mKey.interestOps(SelectionKey.OP_READ | mKey.interestOps());
        }
        catch (Exception ex) {
        }
        spitPending();
        if (!isOpen())
            reportEndPending(mPendingEndException);
    }
    
    @Override
    public boolean isPaused() {
        return mPaused;
    }

    @Override
    public AsyncServer getServer() {
        return mServer;
    }


    public InetSocketAddress getRemoteAddress() {
        return socketAddress;
    }
    
    public int getLocalPort() {
        return mChannel.getLocalPort();
    }

    public Object getSocket() {
        return getChannel().getSocket();
    }

    @Override
    public String charset() {
        return null;
    }
}
