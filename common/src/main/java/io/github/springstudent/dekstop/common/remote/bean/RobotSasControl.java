package io.github.springstudent.dekstop.common.remote.bean;

import java.io.Serializable;

/**
 * 请求 SYSTEM 会话辅助进程生成 SAS(Ctrl+Alt+Del)。
 * SendInput 无法模拟 SAS，必须由 SYSTEM 侧调用 SendSAS API。
 *
 * @author ZhouNing
 */
public class RobotSasControl implements Serializable {

    private static final long serialVersionUID = 1L;
}
