package cn.wildfirechat.proto;

import android.content.Context;
import android.preference.PreferenceManager;
import android.text.TextUtils;

import com.alibaba.fastjson.JSON;
import com.comsince.github.client.AndroidNIOClient;
import com.comsince.github.client.ConnectStatus;
import com.comsince.github.client.PushMessageCallback;
import com.comsince.github.core.ByteBufferList;
import com.comsince.github.core.future.SimpleFuture;
import com.comsince.github.logger.Log;
import com.comsince.github.logger.LoggerFactory;
import com.comsince.github.proto.FSCMessage;
import com.comsince.github.push.Header;
import com.comsince.github.push.Signal;
import com.comsince.github.push.SubSignal;
import com.comsince.github.push.util.AES;
import com.comsince.github.push.util.Base64;
import com.google.protobuf.ByteString;
import com.koushikdutta.async.http.AsyncHttpClient;
import com.koushikdutta.async.http.AsyncHttpPut;
import com.koushikdutta.async.http.AsyncHttpResponse;
import com.koushikdutta.async.http.body.FileBody;
import com.qiniu.android.http.ResponseInfo;
import com.qiniu.android.storage.UpCompletionHandler;
import com.qiniu.android.storage.UpProgressHandler;
import com.qiniu.android.storage.UploadManager;
import com.qiniu.android.storage.UploadOptions;

import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import cn.wildfirechat.ErrorCode;
import cn.wildfirechat.alarm.AlarmWrapper;
import cn.wildfirechat.alarm.Timer;
import cn.wildfirechat.message.MessageContentMediaType;
import cn.wildfirechat.message.core.MessageStatus;
import cn.wildfirechat.model.ProtoMessage;
import cn.wildfirechat.model.ProtoMessageContent;
import cn.wildfirechat.model.ProtoUserInfo;
import cn.wildfirechat.proto.handler.MessageHandler;
import cn.wildfirechat.proto.handler.RequestInfo;
import cn.wildfirechat.proto.upload.ByteBody;
import cn.wildfirechat.proto.model.ConnectMessage;
import cn.wildfirechat.proto.model.MinioMessage;
import cn.wildfirechat.proto.model.QiuTokenMessage;
import cn.wildfirechat.proto.store.ImMemoryStore;
import cn.wildfirechat.proto.upload.FileProgressBody;
import cn.wildfirechat.proto.upload.UploadProgressPercentHandler;

import static cn.wildfirechat.client.ConnectionStatus.ConnectionStatusConnected;
import static cn.wildfirechat.client.ConnectionStatus.ConnectionStatusConnecting;
import static cn.wildfirechat.client.ConnectionStatus.ConnectionStatusReceiveing;
import static cn.wildfirechat.client.ConnectionStatus.ConnectionStatusUnconnected;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_Accept;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_Accept_T;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_Taken;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_End;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_Modify;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Call_Signal;
import static cn.wildfirechat.message.core.MessageContentType.ContentType_Typing;

public abstract class AbstractProtoService implements PushMessageCallback {
    public static Log log = LoggerFactory.getLogger(ProtoService.class);
    private Context context;
    private String userName;
    private String token;
    //switchServer 会在 AndroidNIOClient 的 worker 线程把它置空再重建，
    //而 getConnectedHost()/sendMessage() 在别的线程读它，必须 volatile 才能保证可见性
    private volatile AndroidNIOClient androidNIOClient;
    protected ImMemoryStore imMemoryStore;
    UploadManager uploadManager;
    boolean userQiniu = false;

    public ConcurrentHashMap<Integer, RequestInfo> requestMap = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Long,Timer> timerMap = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Long,Timer> sendMessageTimerMap = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Integer, SimpleFuture> futureMap = new ConcurrentHashMap<>();
    protected List<MessageHandler> messageHandlers = new ArrayList<>();
    public ScheduledExecutorService scheduledExecutorService = Executors.newScheduledThreadPool(1);

    private volatile boolean userDisconnect = false;
    private int reconnectNum = 0;
    private AlarmWrapper alarmWrapper;
    private HeartbeatManager heartbeatManager;
    volatile Timer heartbeatTimer;
    volatile Timer reconnectTimer;
    volatile Timer heartbeatTimeoutTimer;
    volatile Timer connectAckTimeoutTimer;
    //发出 CONNECT 后等待 CONNECT_ACK 的最长时间，超时视为连接不可用，主动重连
    private static final long CONNECT_ACK_TIMEOUT = 10 * 1000;
    volatile long currentReceiveMessageTime = 0;

    public AbstractProtoService(Context context,AlarmWrapper alarmWrapper){
        this.alarmWrapper = alarmWrapper;
        this.context = context;
        this.heartbeatManager = new HeartbeatManager();
    }

    public void connect(String host, int shortPort){
        userDisconnect = false;
        androidNIOClient = new AndroidNIOClient(host,shortPort);
        androidNIOClient.setPushMessageCallback(this);
        reconnect();
    }

    public void stopProtoService(){
        cancelConnectAckTimeoutTimer();
        if(androidNIOClient != null){
            androidNIOClient.setPushMessageCallback(null);
            androidNIOClient.close();
            androidNIOClient = null;
        }
    }

    public void setUserName(String userName){
        this.userName = userName;
        //存储层需要当前用户id来判断群消息中@的是不是自己
        if(imMemoryStore != null){
            imMemoryStore.setUserName(userName);
        }
    }

    public String getUserName(){
        return userName;
    }

    protected Context getContext(){
        return context;
    }

    public void setToken(String token){
        this.token = token;
    }


    @Override
    public void receiveMessage(Header header, ByteBufferList byteBufferList) {
        log.i("receiveMessage signal="+header.getSignal() +" subSignal="+header.getSubSignal()+" messsageId="+header.getMessageId());
        if(Signal.PING != header.getSignal()){
            currentReceiveMessageTime = System.currentTimeMillis();
        }
        for(MessageHandler messageHandler : messageHandlers){
            if(messageHandler.match(header)){
                messageHandler.processMessage(header,byteBufferList);
                break;
            }
        }
    }

    @Override
    public void receiveException(Exception e) {
        log.e("comsince receive exception "+e);
        //降低heartbeat间隔
        heartbeatManager.reportHeartbeatExceptionTime(System.currentTimeMillis());
        JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusUnconnected);
        cancelHeartTimer();
        cancelConnectAckTimeoutTimer();
        if(!userDisconnect && reconnectNum <= 3){
            log.i("reconnect num "+reconnectNum);
            reconnectNum++;
            alarmWrapper.schedule(reconnectTimer =
                    new Timer.Builder().period(reconnectNum * 2 * 1000)
                            .wakeup(true)
                            .action(new Runnable() {
                                @Override
                                public void run() {
                                    log.i("receiveException start reconnect");
                                    reconnect();
                                }
                            }).build());
        }

    }

    /**
     * TCP 建连成功。此时还没登录，只发 CONNECT，等 CONNECT_ACK 回来后才算真正连上
     * （见 {@link #onConnectAck(boolean)}）。在此之前不发心跳、不把状态置为已连接，
     * 避免 ACK 丢失时界面以为在线、消息逐条超时后反复重连。
     */
    @Override
    public void onConnected() {
        log.i("comsince tcp connected, wait connect ack");
        JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnecting);
        cancelReconnectTimer();
        cancelHeartTimer();
        sendConnectMessage();
        scheduleConnectAckTimeout();
    }

    /**
     * 收到 CONNECT_ACK。accepted 为 false 时服务端会主动关闭连接，由 receiveException 走重连逻辑。
     */
    /**
     * 首次拉取的第一批结果已处理（或失败、超时）：仍处于「收取中」才恢复为已连接；
     * 期间断线的话状态已经是连接中 / 未连接，不能覆盖。
     */
    public void onInitialPullFinished() {
        if (JavaProtoLogic.getConnectionStatus() == ConnectionStatusReceiveing) {
            JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnected);
        }
    }

    public void onConnectAck(boolean accepted) {
        onConnectAck(accepted, false);
    }

    /**
     * @param initialPull 本地没有消息游标（首次登录、切换账号、进程重启后），接下来要拉取首屏：
     *                    直接置为「收取中」而不是先置为已连接，避免标题和会话列表在两个状态之间闪一下；
     *                    拉取结束后由 {@link #onInitialPullFinished()} 恢复为已连接
     */
    public void onConnectAck(boolean accepted, boolean initialPull) {
        cancelConnectAckTimeoutTimer();
        if(!accepted){
            log.e("connect ack refused");
            return;
        }
        log.i("comsince connect ack accepted");
        reconnectNum = 0;
        JavaProtoLogic.onConnectionStatusChanged(initialPull ? ConnectionStatusReceiveing : ConnectionStatusConnected);
        cancelHeartbeatTimeoutTimer();
        sendHeartbeat(heartbeatManager.currentHeartInterval());
        refreshMyUserInfo();
    }

    /** 连接建立后刷新自己的用户信息，以同步其他端的资料修改 */
    protected void refreshMyUserInfo(){
    }

    private void scheduleConnectAckTimeout(){
        cancelConnectAckTimeoutTimer();
        alarmWrapper.schedule(connectAckTimeoutTimer =
                new Timer.Builder().period(CONNECT_ACK_TIMEOUT)
                        .wakeup(true)
                        .action(new Runnable() {
                            @Override
                            public void run() {
                                log.i("connect ack timeout "+CONNECT_ACK_TIMEOUT+"ms, force reconnect");
                                forceConnect();
                            }
                        }).build());
    }

    private void cancelConnectAckTimeoutTimer(){
        if(connectAckTimeoutTimer != null){
            alarmWrapper.cancel(connectAckTimeoutTimer);
            connectAckTimeoutTimer = null;
        }
    }

    /**
     * 当前真正连通的 host，未连接时返回 null。
     * 只反映连接状态，不反映用户固定了哪个节点。
     */
    public String getConnectedHost(){
        AndroidNIOClient client = androidNIOClient;
        if(client == null || client.connectStatus != ConnectStatus.CONNECTED){
            return null;
        }
        return client.getCurrentHost();
    }

    public void reconnect(){
        final AndroidNIOClient client = androidNIOClient;
        if(!userDisconnect && client != null){
            client.post(new Runnable() {
                @Override
                public void run() {
                    AndroidNIOClient current = androidNIOClient;
                    if(current == null){
                        log.i("reconnect skipped, client already released");
                        return;
                    }
                    log.i("reconnect status "+current.connectStatus);
                    switch (current.connectStatus){
                        case CONNECTING:
                            break;
                        case CONNECTED:
                            clearSendMessageTimerMap();
                            cancelReconnectTimer();
                            cancelHeartTimer();
                            cancelConnectAckTimeoutTimer();
                            current.close();
                            JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnecting);
                            current.connect();
                            break;
                        case DISCONNECT:
                            clearSendMessageTimerMap();
                            cancelReconnectTimer();
                            cancelHeartTimer();
                            cancelConnectAckTimeoutTimer();
                            JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnecting);
                            current.connect();
                            break;
                    }
                }
            });
        }
    }

    /**
     * 切换到新的 host 并重连，保留会话与本地消息库。
     *
     * 顺序是刻意的，三个竞态都靠它规避：
     * 1) 整个流程经 AndroidNIOClient.post() 提交。该执行器是 static 且核心线程数 1 配无界队列
     *    （永不扩容），因此与队列中积压的 reconnect runnable 严格串行，不会一新一旧同时连。
     * 2) close() 前先摘 pushMessageCallback：否则 60s 连接超时 runnable 会走 receiveException(),
     *    在 reconnectNum <= 3 时排一次重连——那次会连回旧 host。
     * 3) 先 cancelReconnectTimer()，清掉 alarmWrapper 上待触发的重连。
     *
     * AsyncServer.stop() 在非 selector 线程调用时会阻塞到关闭完成，所以本方法不能在主线程执行。
     */
    public void switchServer(String host, int port){
        final AndroidNIOClient oldClient = androidNIOClient;
        if(oldClient == null){
            log.i("switchServer without existing client, connect directly host="+host);
            connect(host, port);
            return;
        }
        final String targetHost = host;
        final int targetPort = port;
        oldClient.post(new Runnable() {
            @Override
            public void run() {
                log.i("switchServer to host="+targetHost+" port="+targetPort);
                cancelHeartTimer();
                cancelConnectAckTimeoutTimer();
                cancelReconnectTimer();
                clearSendMessageTimerMap();
                oldClient.setPushMessageCallback(null);
                oldClient.close();
                androidNIOClient = null;
                reconnectNum = 0;
                JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnecting);
                connect(targetHost, targetPort);
            }
        });
    }

    private void forceConnect(){
        log.i("force connect");
        final AndroidNIOClient client = androidNIOClient;
        if(!userDisconnect && client != null){
            client.post(new Runnable() {
                @Override
                public void run() {
                    AndroidNIOClient current = androidNIOClient;
                    if(current == null){
                        log.i("forceConnect skipped, client already released");
                        return;
                    }
                    clearSendMessageTimerMap();
                    cancelReconnectTimer();
                    cancelHeartTimer();
                    cancelConnectAckTimeoutTimer();
                    resetHeartBeatManager();
                    current.close();
                    JavaProtoLogic.onConnectionStatusChanged(ConnectionStatusConnecting);
                    current.connect();
                }
            });
        }
    }

    private void schedule(){
        heartbeatManager.reportHeartbeatScheduleTime(System.currentTimeMillis());
        cancelHeartTimer();
        alarmWrapper.schedule(heartbeatTimer =
                new Timer.Builder().period(heartbeatManager.currentHeartInterval())
                        .wakeup(true)
                        .action(new Runnable() {
                            @Override
                            public void run() {
                                sendHeartbeat(heartbeatManager.nextHeartbeatInterval());
                            }
                        }).build());
    }

    private void cancelHeartTimer(){
        if(heartbeatTimer != null){
            alarmWrapper.cancel(heartbeatTimer);
        }
        cancelHeartbeatTimeoutTimer();
    }

    private void cancelHeartbeatTimeoutTimer(){
        if(heartbeatTimeoutTimer != null){
            alarmWrapper.cancel(heartbeatTimeoutTimer);
        }
    }

    private void cancelReconnectTimer(){
        if(reconnectTimer != null){
            alarmWrapper.cancel(reconnectTimer);
        }
    }

    private void clearSendMessageTimerMap(){
        for(Timer sendMessageTimer : sendMessageTimerMap.values()){
            if(sendMessageTimer != null){
                alarmWrapper.cancel(sendMessageTimer);
            }
        }
        //更新发送消息失败
        for(RequestInfo requestInfo : requestMap.values()){
            if(requestInfo != null && requestInfo.getProtoMessageId() > 0){
                boolean updateStatus = imMemoryStore.updateMessageStatus(requestInfo.getProtoMessageId(), MessageStatus.Send_Failure.ordinal());
                log.i("set messageId="+requestInfo.getProtoMessageId()+" send failed result="+updateStatus);
                JavaProtoLogic.onSendMessageStatusUpdate(requestInfo.getProtoMessageId(),MessageStatus.Send_Failure.ordinal());
            }
        }
        requestMap.clear();
        sendMessageTimerMap.clear();
    }

    private void resetHeartBeatManager(){
        this.heartbeatManager = new HeartbeatManager();
    }

    /**
     * 在应用在前台时尝试发送心跳指令
     * 在发送指令时需要先判断是否由定时任务尚未执行
     * */
    public void tryHeartbeat(){
        //interval参数不回退
        if(heartbeatTimer != null){
            alarmWrapper.cancel(heartbeatTimer);
        }
        long current = heartbeatManager.currentHeartInterval();
        log.i("try send heartbeat interval "+current);
        sendHeartbeat(current);
    }

    private void sendHeartbeat(long interval){
        String heartInterval = "{\"interval\":" + interval + "}";
        sendMessage(Signal.PING, SubSignal.NONE, 1,heartInterval.getBytes(), new JavaProtoLogic.IGeneralCallback() {
            @Override
            public void onSuccess() {
                log.i("send heartbeat interval "+interval+" success");
                heartbeatManager.reportHeartbeatSendSuccessTime(System.currentTimeMillis());
                schedule();
            }

            @Override
            public void onFailure(int errorCode) {
                log.i("send heartbeat error");
                //降低heartbeat间隔
                heartbeatManager.reportHeartbeatExceptionTime(System.currentTimeMillis());
            }
        });
    }

    private void sendConnectMessage(){
        ConnectMessage connectMessage = new ConnectMessage();
        connectMessage.setUserName(userName);
        byte[] byteToken = Base64.decode(token);
        byte[] aesToken = AES.AESDecrypt(byteToken,"",false);
        log.i("sendConnectMessage userName "+userName+" token "+token+" aesToken "+aesToken);
        String allToken = new String(aesToken);

        String pwd = allToken.substring(0,allToken.indexOf("|"));
        allToken = allToken.substring(allToken.indexOf("|")+1);
        String secret = allToken.substring(0,allToken.indexOf("|"));
        log.i("pwd->"+pwd+ " secret-> "+secret);
        //利用secret加密pwd
        byte[] pwdAES = AES.AESEncrypt(Base64.decode(pwd),secret);
        log.i("base64 pwd encrypt->"+Base64.encode(pwdAES));
        connectMessage.setPassword(Base64.encode(pwdAES));
        connectMessage.setClientIdentifier(PreferenceManager.getDefaultSharedPreferences(context).getString("mars_core_uid", ""));
        log.i("send connectMessage "+ JSON.toJSONString(connectMessage));
        sendMessage(Signal.CONNECT, SubSignal.NONE, JSON.toJSONString(connectMessage).getBytes(),null);
    }

    protected void sendMessage(Signal signal,SubSignal subSignal,byte[] message,Object callback){
        sendMessage(signal,subSignal,0,message,callback);
    }

    protected void sendMessage(Signal signal,SubSignal subSignal,long protoMessageId,byte[] message,Object callback){
        scheduledExecutorService.execute(new Runnable() {
            @Override
            public void run() {
                //messageid最大不超过4898,以为私有协议messageId最大只支持65535
                int messageId = PreferenceManager.getDefaultSharedPreferences(context).getInt("message_id",0);
                PreferenceManager.getDefaultSharedPreferences(context).edit().putInt("message_id",messageId + 1).apply();

                if(messageId > 65535){
                    messageId = 0;
                }
                log.i("sendMessage send signal "+signal+" subSignal "+subSignal+" messageId "+messageId);
                //switchServer 期间 androidNIOClient 会短暂为 null，此处与 asyncSocket == null 同义处理：
                //不写 socket，其余流程（requestMap + 超时定时器）照常，由超时把消息标记为发送失败
                AndroidNIOClient client = androidNIOClient;
                if(client != null){
                    client.sendMessage(signal, subSignal,messageId, message);
                } else {
                    log.e("sendMessage skipped, client released signal="+signal+" subSignal="+subSignal);
                }
                if(callback != null){
                    RequestInfo requestInfo = new RequestInfo(signal,subSignal,callback.getClass(),callback);
                    requestInfo.setProtoMessageId(protoMessageId);
                    requestMap.put(messageId,requestInfo);
                }

                int finalMessageId = messageId;
                //只有消息发送才需要重试
                if(subSignal == SubSignal.MS){
                    Timer sendMsTimer = new Timer.Builder().period(5 * 1000)
                            .wakeup(true)
                            .action(new Runnable() {
                                @Override
                                public void run() {
                                    log.i("send message result timeout messageId="+finalMessageId);
                                    RequestInfo requestInfo = requestMap.remove(finalMessageId);
                                    if(requestInfo != null && requestInfo.getCallback() != null && protoMessageId != 0){
                                        log.i("send message "+finalMessageId+" timeout");

                                        //发送失败更新消息状态
                                        try {
                                            Method onFailure = requestInfo.getType().getMethod("onFailure",int.class);
                                            onFailure.invoke(requestInfo.getCallback(),ErrorCode.SERVICE_DIED);
                                            imMemoryStore.updateMessageStatus(requestInfo.getProtoMessageId(),MessageStatus.Send_Failure.ordinal());
                                        } catch (Exception e) {
                                            log.e("send message error "+finalMessageId,e);
                                        }

                                        //重新加入到请求队列
//                                        requestMap.put(finalMessageId,requestInfo);
//                                        saveProtoMessageIds();

                                        //如果发送失败，代表链接断开，需要重连
                                        forceConnect();
                                    }
                                }
                            }).build();
                    sendMessageTimerMap.put(Long.valueOf(finalMessageId),sendMsTimer);
                    alarmWrapper.schedule(sendMsTimer);
                }

                if(signal == Signal.PING){
                    alarmWrapper.schedule(heartbeatTimeoutTimer = new Timer.Builder().period(5 * 1000)
                            .wakeup(true)
                            .action(new Runnable() {
                                @Override
                                public void run() {
                                    log.i("send ping result timeout messageId="+finalMessageId);
                                    //只有当心跳间隔内没有发送任何数据，才进行超时处理
                                    long diff = System.currentTimeMillis() - currentReceiveMessageTime;
                                    log.i("current diff receive message time="+diff);
                                    if(diff < HeartbeatManager.MIN_HEARTBEAT_INTERVAL){
                                        return;
                                    }

                                    RequestInfo requestInfo = requestMap.remove(finalMessageId);
                                    if(requestInfo != null && requestInfo.getCallback() != null){
                                        log.i("send heartbeat "+finalMessageId+" timeout");

                                        //发送失败更新消息状态
                                        try {
                                            Method onFailure = requestInfo.getType().getMethod("onFailure",int.class);
                                            onFailure.invoke(requestInfo.getCallback(),ErrorCode.SERVICE_DIED);
                                        } catch (Exception e) {
                                            log.e("send heartbeat error "+finalMessageId,e);
                                        }
                                        //如果发送失败，代表链接断开，需要重连
                                        // try to rebuild selector first to mitigate stuck select()
//                                        if(androidNIOClient != null){
//                                            androidNIOClient.rebuildSelector();
//                                        }
                                        forceConnect();

                                    }
                                }
                            }).build());
                }
            }
        });
    }

    public void cancelSendMessageTimer(long messageId){
        Timer timer = sendMessageTimerMap.remove(messageId);
        if(timer != null){
            alarmWrapper.cancel(timer);
        }
    }

    protected void saveProtoMessageIds(){
        Set<String> protoIdsSet = new HashSet<>();
        for(RequestInfo requestInfo : requestMap.values()){
           if(requestInfo.getSubSignal() == SubSignal.MS){
               protoIdsSet.add(String.valueOf(requestInfo.getProtoMessageId()));
           }
        }
        log.i("save proto messageIds "+protoIdsSet);
        imMemoryStore.saveRequestProtoMessageIds(protoIdsSet);
    }

    public void removeProtoMessageId(String protoMessageId){
        Set<String> protoMessagesSet = imMemoryStore.getRequestProtoMessageIds();
        protoMessagesSet.remove(protoMessageId);
        imMemoryStore.saveRequestProtoMessageIds(protoMessagesSet);
    }

    protected void updateMessageStatus(){
        Set<String> protoMessagesSet = imMemoryStore.getRequestProtoMessageIds();
        log.i("update  protoMessageIds "+protoMessagesSet);
        for(String protoMessageId : protoMessagesSet){
            imMemoryStore.updateMessageStatus(Long.valueOf(protoMessageId),MessageStatus.Send_Failure.ordinal());
        }
    }

    public void resendMessage(){
        for(Map.Entry<Integer,RequestInfo> requestInfoEntry : requestMap.entrySet()){
            int messageId = requestInfoEntry.getKey();
            RequestInfo requestInfo = requestInfoEntry.getValue();
            //remove send fail protoMessageId
            removeProtoMessageId(String.valueOf(requestInfo.getProtoMessageId()));
            if(requestInfo.getSignal() == Signal.PUBLISH && requestInfo.getSubSignal() == SubSignal.MS){
                log.i("resendMessage send signal "+requestInfo.getSignal()+" subSignal "+requestInfo.getSubSignal()+" messageId "+messageId+" protoMessageID "+requestInfo.getProtoMessageId());
                ProtoMessage protoMessage = imMemoryStore.getMessage(requestInfo.getProtoMessageId());
                WFCMessage.Message wfcMessage = convertWFCMessage(protoMessage);
                AndroidNIOClient resendClient = androidNIOClient;
                if(resendClient != null){
                    resendClient.sendMessage(requestInfo.getSignal(), requestInfo.getSubSignal(),messageId, wfcMessage.toByteArray());
                } else {
                    log.e("resendMessage skipped, client released messageId="+messageId);
                }
                requestInfo.increaseRetryCount();
                Timer timer = timerMap.get(requestInfo.getProtoMessageId());
                if(timer != null){
                    alarmWrapper.cancel(timer);
                }
                timer = timerMap.put(requestInfo.getProtoMessageId(),new Timer.Builder().period(5 * 1000)
                        .wakeup(true)
                        .action(new Runnable() {
                            @Override
                            public void run() {
                                RequestInfo requestInfo = requestMap.remove(messageId);
                                if(requestInfo != null && requestInfo.getCallback() != null){
                                    log.i("resend message timeout");
                                    try {
                                        if(requestInfo.getRetryCount() > 3){
                                            Method onFailure = requestInfo.getType().getMethod("onFailure",int.class);
                                            onFailure.invoke(requestInfo.getCallback(),ErrorCode.SERVICE_DIED);
                                            imMemoryStore.updateMessageStatus(requestInfo.getProtoMessageId(),MessageStatus.Send_Failure.ordinal());
                                        } else {
                                            log.i("reconnect for resend "+requestInfo.getRetryCount());
                                            requestMap.put(messageId,requestInfo);
                                            saveProtoMessageIds();
                                        }

                                        //如果发送失败，代表链接断开，需要重连
                                        forceConnect();
                                    } catch (NoSuchMethodException e) {
                                        e.printStackTrace();
                                    } catch (IllegalAccessException e) {
                                        e.printStackTrace();
                                    } catch (InvocationTargetException e) {
                                        e.printStackTrace();
                                    }
                                }
                            }
                        }).build());
                alarmWrapper.schedule(timer);

            }
        }
        updateMessageStatus();
    }

    protected SimpleFuture sendMessageSync(Signal signal,SubSignal subSignal,byte[] message){
        SimpleFuture simpleFuture = new SimpleFuture();
        scheduledExecutorService.execute(new Runnable() {
            @Override
            public void run() {
                int messageId = PreferenceManager.getDefaultSharedPreferences(context).getInt("message_id",0);
                if(messageId > 4898){
                    messageId = 0;
                }
                log.i("sendMessageSync send signal "+signal+" subSignal "+subSignal+" messageId "+messageId);
                futureMap.put(messageId,simpleFuture);
                AndroidNIOClient client = androidNIOClient;
                if(client != null){
                    client.sendMessage(signal, subSignal,messageId, message);
                } else {
                    log.e("sendMessageSync skipped, client released signal="+signal+" subSignal="+subSignal);
                }
                PreferenceManager.getDefaultSharedPreferences(context).edit().putInt("message_id",++messageId).apply();
            }
        });
        return simpleFuture;
    }



    public void disConnect(int clearSession){
        imMemoryStore.stop();
        cancelHeartTimer();
        cancelConnectAckTimeoutTimer();
        cancelReconnectTimer();
        userDisconnect = true;
        byte[] body = new byte[1];
        body[0] = (byte) clearSession;
        sendMessage(Signal.DISCONNECT,SubSignal.NONE,body,null);
    }



    public void uploadMedia(byte[] data, int mediaType, JavaProtoLogic.IUploadMediaCallback callback){
        if(userQiniu){
            QiuTokenMessage qiuTokenMessage = getQiniuUploadToken(mediaType);
            if(qiuTokenMessage != null){
                String token = qiuTokenMessage.getToken();
                String domain = qiuTokenMessage.getDomain();
                String key = mediaType+"-"+getUserName()+"-"+System.currentTimeMillis();
                log.i("upload media type "+mediaType +" token "+token +" domain "+domain+" key "+key);

                uploadManager.put(data, key, token, new UpCompletionHandler() {
                    @Override
                    public void complete(String key, ResponseInfo info, JSONObject response) {
                        log.i("key "+key+" info "+info );
                        if(info.statusCode == 200){
                            callback.onSuccess(domain+key);
                        } else {
                            callback.onFailure(ErrorCode.FILE_NOT_EXIST);
                        }
                    }
                },null);
            } else {
                callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
            }
        } else {
            String key = mediaType+"-"+getUserName()+"-"+System.currentTimeMillis()+".png";
            MinioMessage minioMessage = getMinioMessage(mediaType,key);
            if(minioMessage != null){
                AsyncHttpPut asyncHttpPut = new AsyncHttpPut(minioMessage.getUrl());
                ByteBody byteBody = new ByteBody(data);
                asyncHttpPut.setBody(byteBody);
                AsyncHttpClient.getDefaultInstance().executeString(asyncHttpPut, new AsyncHttpClient.StringCallback() {
                    @Override
                    public void onCompleted(Exception e, AsyncHttpResponse source, String result) {
                        if(e != null){
                            e.printStackTrace();
                            callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
                        } else {
                            callback.onSuccess(minioMessage.getDomain()+"/"+key);
                        }
                    }
                });
            } else {
                callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
            }
        }

    }

    protected void uploadMedia(String data, int mediaType, JavaProtoLogic.IUploadMediaCallback callback){
        if(userQiniu){
            QiuTokenMessage qiuTokenMessage = getQiniuUploadToken(mediaType);
            if(qiuTokenMessage != null){
                String token = qiuTokenMessage.getToken();
                String domain = qiuTokenMessage.getDomain();
                String key = mediaType+"-"+getUserName()+"-"+System.currentTimeMillis()+"-"+data;
                log.i("upload media type "+mediaType +" token "+token +" domain "+domain+" key "+key);

                uploadManager.put(data, key, token, new UpCompletionHandler() {
                    @Override
                    public void complete(String key, ResponseInfo info, JSONObject response) {
                        log.i("key "+key+" info "+info );
                        if(info.statusCode == 200){
                            callback.onSuccess(domain+key);
                        } else {
                            callback.onFailure(ErrorCode.FILE_NOT_EXIST);
                        }
                    }
                },new UploadOptions(null, null, false, new UpProgressHandler() {
                    @Override
                    public void progress(String key, double percent) {
                        log.i("upload key "+key+" percent "+percent);
                        callback.onProgress((long) (100 * percent),100);
                    }
                }, null));
            } else {
                callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
            }
        } else {
            File file = new File(data);
            String name = file.getName();
            if(mediaType == MessageContentMediaType.VOICE.getValue()){
                //对于一些文件需要加后缀,不然无法下载
                name = name +".amr";
            }
            String key = mediaType+"-"+getUserName()+"-"+System.currentTimeMillis()+"-"+name;
            MinioMessage minioMessage = getMinioMessage(mediaType,key);
            if(minioMessage != null){
                log.i("get upload domain "+minioMessage.getDomain() +" url "+minioMessage.getUrl());
                AsyncHttpPut asyncHttpPut = new AsyncHttpPut(minioMessage.getUrl());
//                FileBody body = new FileBody(file);
                FileProgressBody body = new FileProgressBody(file, new UploadProgressPercentHandler() {
                    @Override
                    public void progress(double percent) {
//                        log.i("upload percent "+percent);
                        callback.onProgress((long) (100 * percent),100);
                    }
                });
                asyncHttpPut.setBody(body);
                AsyncHttpClient.getDefaultInstance().executeString(asyncHttpPut, new AsyncHttpClient.StringCallback() {
                    @Override
                    public void onCompleted(Exception e, AsyncHttpResponse source, String result) {
                        if(e != null){
                            e.printStackTrace();
                            callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
                        } else {
                            callback.onSuccess(minioMessage.getDomain()+"/"+key);
                        }
                    }
                });
            } else {
                callback.onFailure(ErrorCode.SERVICE_EXCEPTION);
            }

        }
    }

    private QiuTokenMessage getQiniuUploadToken(int mediaType){
        byte[] type = new byte[1];
        type[0] = (byte)mediaType;
        SimpleFuture<QiuTokenMessage> tokenFuture = sendMessageSync(Signal.PUBLISH,SubSignal.GQNUT,type);
        try {
            return tokenFuture.get(200, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    private MinioMessage getMinioMessage(int mediaType, String key){
        FSCMessage.GetMinioUploadUrlRequest.Builder builder = FSCMessage.GetMinioUploadUrlRequest.newBuilder();
        builder.setType(mediaType);
        builder.setKey(key);
        SimpleFuture<MinioMessage> minioMessageSimpleFuture = sendMessageSync(Signal.PUBLISH,SubSignal.GMURL,builder.build().toByteArray());
        try {
            return minioMessageSimpleFuture.get(2000,TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }


    public ProtoUserInfo convertUser(WFCMessage.User user){
        ProtoUserInfo protoUserInfo = new ProtoUserInfo();
        protoUserInfo.setUid(user.getUid());
        protoUserInfo.setEmail(user.getEmail());
        protoUserInfo.setDisplayName(user.getDisplayName());
        protoUserInfo.setMobile(user.getMobile());
        protoUserInfo.setName(user.getName());
        protoUserInfo.setAddress(user.getAddress());
        protoUserInfo.setPortrait(user.getPortrait());
        return protoUserInfo;
    }


    public ProtoMessage convertProtoMessage(WFCMessage.Message message){
        ProtoMessage messageResponse = new ProtoMessage();
//        log.i("receive current user "+userName +" fromuser "+message.getFromUser()+" target "+message.getToUser() +"message "+message.getContent().getSearchableContent()
//        +"media type "+message.getContent().getMediaType()+" remote url "+message.getContent().getRemoteMediaUrl()
//        +" messageId "+message.getMessageId()+" contentType "+message.getContent().getType()+" content "+message.getContent().getContent());
        if(message.getFromUser().equals(userName)){
            messageResponse.setDirection(0);
            messageResponse.setStatus(MessageStatus.Sent.value());
        } else {
            messageResponse.setDirection(1);
            messageResponse.setStatus(MessageStatus.Unread.value());
        }
        //收到消息这里messageId设置服务端传来的localMessageId
        if(message.getLocalMessageId() > 0){
            messageResponse.setMessageId(message.getLocalMessageId());
        } else {
            messageResponse.setMessageId(message.getMessageId());
        }
        messageResponse.setMessageUid(message.getMessageId());
        messageResponse.setTimestamp(message.getServerTimestamp());
        WFCMessage.Conversation conversation  = message.getConversation();
        messageResponse.setConversationType(conversation.getType());

        messageResponse.setTarget(message.getConversation().getTarget());
        messageResponse.setFrom(message.getFromUser());
        if(conversation.getType() == ProtoConstants.ConversationType.ConversationType_Private){
            if(!message.getFromUser().equals(userName)){
                messageResponse.setTarget(message.getFromUser());
                messageResponse.setFrom(message.getFromUser());
            } else {
                messageResponse.setTarget(message.getConversation().getTarget());
                messageResponse.setFrom(message.getFromUser());
            }
        }


        messageResponse.setLine(conversation.getLine());
        WFCMessage.MessageContent messageContent = message.getContent();
        ProtoMessageContent messageContentResponse = new ProtoMessageContent();
        messageContentResponse.setType(messageContent.getType());
        messageContentResponse.setBinaryContent(messageContent.getData().toByteArray());
        if(messageContent.getData() != null){
//            log.i("bintray content "+new String(messageContent.getData().toByteArray()));
        }
        messageContentResponse.setContent(messageContent.getContent());
        messageContentResponse.setPushContent(messageContent.getPushContent());
        messageContentResponse.setSearchableContent(messageContent.getSearchableContent());
        messageContentResponse.setMediaType(messageContent.getMediaType());
        messageContentResponse.setMentionedType(messageContent.getMentionedType());
        if(messageContent.getMentionedTargetCount() > 0){
            messageContentResponse.setMentionedTargets(messageContent.getMentionedTargetList().toArray(new String[0]));
        }
        messageContentResponse.setRemoteMediaUrl(messageContent.getRemoteMediaUrl());
        messageResponse.setContent(messageContentResponse);
        return messageResponse;
    }

    public WFCMessage.Message convertWFCMessage(ProtoMessage messageResponse){
        WFCMessage.Message.Builder builder = WFCMessage.Message.newBuilder();
        log.i("send fromuser "+messageResponse.getFrom()+" target "+messageResponse.getTarget() +
                " content type "+messageResponse.getContent().getType()+" tos "+messageResponse.getTos()+"direct "+messageResponse.getDirection()
                + "status "+messageResponse.getStatus()+" messageUid "+messageResponse.getMessageUid() +" messageId "+messageResponse.getMessageId());
        builder.setFromUser(messageResponse.getFrom());
        builder.setLocalMessageId(messageResponse.getMessageId());
        if(messageResponse.getTos() != null){
            builder.addAllTo(Arrays.asList(messageResponse.getTos()));
        }
        WFCMessage.Conversation conversation = WFCMessage.Conversation.newBuilder()
                .setType(messageResponse.getConversationType())
                .setLine(messageResponse.getLine())
                .setTarget(messageResponse.getTarget())
                .build();
        builder.setConversation(conversation);
        WFCMessage.MessageContent.Builder messageContentBuilder = WFCMessage.MessageContent.newBuilder();
        messageContentBuilder.setType(messageResponse.getContent().getType());
        if(!TextUtils.isEmpty(messageResponse.getContent().getSearchableContent())){
            messageContentBuilder.setSearchableContent(messageResponse.getContent().getSearchableContent());
        }
        if(!TextUtils.isEmpty(messageResponse.getContent().getPushContent())){
            messageContentBuilder.setPushContent(messageResponse.getContent().getPushContent());
        }
        if(messageResponse.getContent().getBinaryContent() != null){
//            log.i("bintray content "+new String(messageResponse.getContent().getBinaryContent()));
            messageContentBuilder.setData(ByteString.copyFrom(messageResponse.getContent().getBinaryContent()));
        }
        if(!TextUtils.isEmpty(messageResponse.getContent().getContent())){
            messageContentBuilder.setContent(messageResponse.getContent().getContent());
        }
        messageContentBuilder.setMentionedType(messageResponse.getContent().getMentionedType());
        List<String> mentionTargets = new ArrayList<>();
        Collections.addAll(mentionTargets,messageResponse.getContent().getMentionedTargets());
        messageContentBuilder.addAllMentionedTarget(mentionTargets);

        messageContentBuilder.setMediaType(messageResponse.getContent().getMediaType());
        if(!TextUtils.isEmpty(messageResponse.getContent().getRemoteMediaUrl())){
            messageContentBuilder.setRemoteMediaUrl(messageResponse.getContent().getRemoteMediaUrl());
        }
        log.i("localmediaurl "+messageResponse.getContent().getLocalMediaPath()
                +" remotemedieurl "+messageResponse.getContent().getRemoteMediaUrl()
               +" localcontent "+messageResponse.getContent().getLocalContent()
    +" mediaType "+messageResponse.getContent().getMediaType());

        if(isTransparentFlag(messageResponse.getContent().getType())){
            messageContentBuilder.setPersistFlag(ProtoConstants.PersistFlag.Transparent);
        }

        builder.setContent(messageContentBuilder.build());
        return builder.build();
    }

    public WFCMessage.MessageContent convert2WfcMessageContent(ProtoMessageContent protoMessageContent){
        if(protoMessageContent != null){
            WFCMessage.MessageContent.Builder wfcMessageContentBuilder = WFCMessage.MessageContent.newBuilder();
            wfcMessageContentBuilder.setContent(protoMessageContent.getContent());
            wfcMessageContentBuilder.setType(protoMessageContent.getType());
            wfcMessageContentBuilder.setPushContent(protoMessageContent.getPushContent());
            wfcMessageContentBuilder.setMediaType(protoMessageContent.getMediaType());
            wfcMessageContentBuilder.setMentionedType(protoMessageContent.getMentionedType());
            wfcMessageContentBuilder.setSearchableContent(protoMessageContent.getSearchableContent());
            return wfcMessageContentBuilder.build();
        } else {
            return null;
        }

    }

    private boolean isTransparentFlag(int contentType){
        return contentType == ContentType_Typing ||
                contentType == ContentType_Call_Accept_T ||
                contentType == ContentType_Call_Signal ||
                contentType == ContentType_Call_End ||
                contentType == ContentType_Call_Modify ||
                contentType == ContentType_Call_Accept ||
                contentType == ContentType_Call_Taken ;
    }
}
