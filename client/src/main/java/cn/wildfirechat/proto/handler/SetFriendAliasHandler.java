package cn.wildfirechat.proto.handler;

import com.comsince.github.push.Header;
import com.comsince.github.push.Signal;
import com.comsince.github.push.SubSignal;

import cn.wildfirechat.proto.ProtoService;

/**
 * 设置好友别名（FALS）的应答，payload 首字节为错误码，回调逻辑与 QuitGroupHandler 一致
 */
public class SetFriendAliasHandler extends QuitGroupHandler {

    public SetFriendAliasHandler(ProtoService protoService) {
        super(protoService);
    }

    @Override
    public boolean match(Header header) {
        return Signal.PUB_ACK == header.getSignal() && SubSignal.FALS == header.getSubSignal();
    }
}
