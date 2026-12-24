package com.mola.cmd.proxy.app.acp.talkto.model;

/**
 * 通讯录条目，对应 acpConfig.json 中 robot.contacts[] 的单个元素。
 * 仅本地联系人生效。保留旧字段用于识别并忽略历史远程配置。
 */
public class ContactRef {

    /** 目标 robot 名称 */
    private String name;

    /** 备注说明，帮助 LLM 判断何时联系。 */
    private String remark;

    /** 旧版跨 chatter 目标 */
    private String chatterId;

    /** 是否为远程联系人（跨 chatter） */
    private boolean isRemote;

    public ContactRef() {}

    public ContactRef(String name, String remark) {
        this.name = name;
        this.remark = remark;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }

    public String getChatterId() { return chatterId; }
    public void setChatterId(String chatterId) { this.chatterId = chatterId; }

    public boolean isRemote() { return isRemote; }
    public void setRemote(boolean remote) { isRemote = remote; }
}
