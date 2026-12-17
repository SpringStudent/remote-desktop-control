package io.github.springstudent.dekstop.common.protocol;

import io.github.springstudent.dekstop.common.bean.Constants;
import io.github.springstudent.dekstop.common.command.*;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.CorruptedFrameException;

import java.io.IOException;
import java.util.List;

import static java.lang.String.format;

/**
 * @author ZhouNing
 * @date 2024/12/10 20:45
 **/
public class NettyDecoder extends ByteToMessageDecoder {
    @Override
    protected void decode(ChannelHandlerContext channelHandlerContext, ByteBuf byteBuf, List<Object> list) throws Exception {
        if (byteBuf.readableBytes() < 6) {
            return;
        }
        byteBuf.markReaderIndex();
        Cmd.decodeMagicNumber(byteBuf);
        CmdType cmdType = Cmd.decodeEnum(byteBuf, CmdType.class);
        int wireSize = Cmd.decodeWireSize(byteBuf);
        // 分层上限:画面帧才可能合法地大(全量复位帧),控制类命令负载都很小,单独收紧,
        // 防止恶意 wireSize 让未到齐帧的累积缓冲按 64MB 级别占用堆内存。
        final int maxWireSize = cmdType == CmdType.Capture ? Constants.MAX_FRAME_SIZE : Constants.MAX_CONTROL_FRAME_SIZE;
        if (wireSize < 0 || wireSize > maxWireSize) {
            throw new CorruptedFrameException(format("invalid wireSize=%d, cmdType=%s, maxWireSize=%d", wireSize, cmdType, maxWireSize));
        }
        if (byteBuf.readableBytes() < wireSize) {
            byteBuf.resetReaderIndex();
            return;
        }
        // 只把本帧的负载交给命令解码器,防止任一字段长度读取越界到下一帧,并统一校验是否恰好消费完。
        final ByteBuf frame = byteBuf.readSlice(wireSize);
        final Cmd cmd;
        switch (cmdType) {
            case ReqPing:
                cmd = new CmdReqPing();
                break;
            case ResPong:
                cmd = new CmdResPong();
                break;
            case ReqCapture:
                cmd = CmdReqCapture.decode(frame);
                break;
            case ResCapture:
                cmd = CmdResCapture.decode(frame);
                break;
            case ResCliInfo:
                cmd = CmdResCliInfo.decode(frame);
                break;
            case Capture:
                cmd = CmdCapture.decode(frame);
                break;
            case CaptureConfig:
                cmd = CmdCaptureConf.decode(frame);
                break;
            case CompressorConfig:
                cmd = CmdCompressorConf.decode(frame);
                break;
            case KeyControl:
                cmd = CmdKeyControl.decode(frame);
                break;
            case MouseControl:
                cmd = CmdMouseControl.decode(frame);
                break;
            case ClipboardText:
                cmd = CmdClipboardText.decode(frame);
                break;
            case ReqRemoteClipboard:
                cmd = new CmdReqRemoteClipboard();
                break;
            case ClipboardTransfer:
                cmd = CmdClipboardTransfer.decode(frame);
                break;
            case ResRemoteClipboard:
                cmd = new CmdResRemoteClipboard();
                break;
            case ReqCliInfo:
                cmd = CmdReqCliInfo.decode(frame);
                break;
            case SelectScreen:
                cmd = CmdSelectScreen.decode(frame);
                break;
            case ChangePwd:
                cmd = CmdChangePwd.decode(frame);
                break;
            case P2POffer:
                cmd = CmdP2POffer.decode(frame);
                break;
            case P2PAnswer:
                cmd = CmdP2PAnswer.decode(frame);
                break;
            case ReqOpen:
                cmd = CmdReqOpen.decode(frame);
                break;
            case ResOpen:
                cmd = CmdResOpen.decode(frame);
                break;
            default:
                throw new IllegalArgumentException(format("unknown cmdType=%s", cmdType));
        }
        if (frame.isReadable()) {
            throw new IOException(format("cmdType=%s wireSize=%d not fully consumed, remaining=%d",
                    cmdType, wireSize, frame.readableBytes()));
        }
        list.add(cmd);
    }
}
