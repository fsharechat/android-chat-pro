package com.comsince.github.core;

import com.comsince.github.core.callback.CompletedCallback;
import com.comsince.github.core.callback.ConnectCallback;

import org.junit.Test;

import java.io.DataInputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 发送队列：发送缓冲区写满、多线程并发写时，对端收到的字节流必须逐帧完整、同一线程内保序。
 * 修复前 Util.writeAll 共用一个 WritableCallback，后写的会覆盖前一帧没写完的剩余数据，导致字节流错位。
 */
public class AsyncNetworkSocketWriteQueueTest {

    private static final int THREADS = 4;
    private static final int FRAMES_PER_THREAD = 50;
    // 单帧 64KB，总量约 12.8MB，远超本机 socket 发送 + 接收缓冲区，必然出现部分写
    private static final int PAYLOAD = 64 * 1024;

    @Test
    public void concurrentWritesUnderBackpressureKeepFramesIntact() throws Exception {
        final ServerSocket serverSocket = new ServerSocket(0);
        serverSocket.setReceiveBufferSize(8 * 1024);
        final int port = serverSocket.getLocalPort();

        AsyncServer asyncServer = new AsyncServer("WriteQueueTest");
        final AtomicReference<AsyncSocket> socketRef = new AtomicReference<AsyncSocket>();
        final CountDownLatch connected = new CountDownLatch(1);
        asyncServer.connectSocket(new InetSocketAddress("127.0.0.1", port), new ConnectCallback() {
            @Override
            public void onConnectCompleted(Exception ex, AsyncSocket socket) {
                socketRef.set(socket);
                connected.countDown();
            }
        });
        Socket peer = serverSocket.accept();
        assertTrue(connected.await(5, TimeUnit.SECONDS));
        final AsyncSocket socket = socketRef.get();
        assertNotNull(socket);

        final int total = THREADS * FRAMES_PER_THREAD;
        final CountDownLatch written = new CountDownLatch(total);
        final AtomicInteger failures = new AtomicInteger();
        final CompletedCallback callback = new CompletedCallback() {
            @Override
            public void onCompleted(Exception ex) {
                if (ex != null)
                    failures.incrementAndGet();
                written.countDown();
            }
        };

        List<Thread> writers = new ArrayList<Thread>();
        for (int t = 0; t < THREADS; t++) {
            final int threadId = t;
            Thread w = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (int seq = 0; seq < FRAMES_PER_THREAD; seq++) {
                        Util.writeAll(socket, frame(threadId, seq), callback);
                    }
                }
            });
            writers.add(w);
        }
        for (Thread w : writers)
            w.start();

        // 对端先不读，让客户端发送缓冲区写满，逼出部分写和 OP_WRITE 路径
        Thread.sleep(500);

        DataInputStream in = new DataInputStream(peer.getInputStream());
        Map<Integer, Integer> nextSeq = new HashMap<Integer, Integer>();
        byte[] payload = new byte[PAYLOAD];
        for (int i = 0; i < total; i++) {
            int threadId = in.readInt();
            int seq = in.readInt();
            int len = in.readInt();
            assertEquals("frame length", PAYLOAD, len);
            in.readFully(payload);
            for (int k = 0; k < PAYLOAD; k++) {
                if (payload[k] != fill(threadId, seq)) {
                    throw new AssertionError("frame corrupted thread=" + threadId + " seq=" + seq + " offset=" + k);
                }
            }
            Integer expected = nextSeq.get(threadId);
            assertEquals("frame order of thread " + threadId, expected == null ? 0 : expected.intValue(), seq);
            nextSeq.put(threadId, seq + 1);
        }

        assertTrue(written.await(10, TimeUnit.SECONDS));
        assertEquals(0, failures.get());
        for (int t = 0; t < THREADS; t++)
            assertEquals(Integer.valueOf(FRAMES_PER_THREAD), nextSeq.get(t));

        peer.close();
        serverSocket.close();
        asyncServer.stop();
    }

    @Test
    public void pendingWritesFailWhenSocketClosed() throws Exception {
        final ServerSocket serverSocket = new ServerSocket(0);
        serverSocket.setReceiveBufferSize(8 * 1024);
        AsyncServer asyncServer = new AsyncServer("WriteQueueCloseTest");
        final AtomicReference<AsyncSocket> socketRef = new AtomicReference<AsyncSocket>();
        final CountDownLatch connected = new CountDownLatch(1);
        asyncServer.connectSocket(new InetSocketAddress("127.0.0.1", serverSocket.getLocalPort()), new ConnectCallback() {
            @Override
            public void onConnectCompleted(Exception ex, AsyncSocket socket) {
                socketRef.set(socket);
                connected.countDown();
            }
        });
        Socket peer = serverSocket.accept();
        assertTrue(connected.await(5, TimeUnit.SECONDS));
        AsyncSocket socket = socketRef.get();

        // 对端不读，写入远超缓冲区的数据，让队列里积压
        final int count = 100;
        final CountDownLatch done = new CountDownLatch(count);
        final AtomicInteger failures = new AtomicInteger();
        for (int i = 0; i < count; i++) {
            Util.writeAll(socket, frame(0, i), new CompletedCallback() {
                @Override
                public void onCompleted(Exception ex) {
                    if (ex != null)
                        failures.incrementAndGet();
                    done.countDown();
                }
            });
        }
        Thread.sleep(300);
        socket.close();

        // 每个写请求都必须有回调：写完的成功，积压的以失败结束，不能悄悄丢掉
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertTrue("some pending writes should fail, failures=" + failures.get(), failures.get() > 0);

        peer.close();
        serverSocket.close();
        asyncServer.stop();
    }

    private static byte fill(int threadId, int seq) {
        return (byte) (threadId * 31 + seq);
    }

    private static ByteBufferList frame(int threadId, int seq) {
        ByteBuffer bb = ByteBuffer.allocate(12 + PAYLOAD);
        bb.putInt(threadId);
        bb.putInt(seq);
        bb.putInt(PAYLOAD);
        byte b = fill(threadId, seq);
        for (int i = 0; i < PAYLOAD; i++)
            bb.put(b);
        bb.flip();
        ByteBufferList list = new ByteBufferList();
        list.add(bb);
        return list;
    }
}
