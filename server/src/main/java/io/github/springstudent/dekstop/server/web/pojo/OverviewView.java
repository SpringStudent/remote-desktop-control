package io.github.springstudent.dekstop.server.web.pojo;

import java.util.ArrayList;
import java.util.List;

/**
 * 监控页面一次拉取的完整快照。
 */
public class OverviewView {

    /**
     * 服务端生成快照的时间(毫秒时间戳),前端用于校正本机时钟偏差。
     */
    private long serverTime;

    private List<DeviceView> devices = new ArrayList<>();

    private List<ControlRelationView> relations = new ArrayList<>();

    public long getServerTime() {
        return serverTime;
    }

    public void setServerTime(long serverTime) {
        this.serverTime = serverTime;
    }

    public List<DeviceView> getDevices() {
        return devices;
    }

    public void setDevices(List<DeviceView> devices) {
        this.devices = devices;
    }

    public List<ControlRelationView> getRelations() {
        return relations;
    }

    public void setRelations(List<ControlRelationView> relations) {
        this.relations = relations;
    }

}
