package com.mola.cmd.proxy.app.acp.memory.model;

/**
 * 记忆系统配置，对应 robot 级别的 "memory" 字段。
 * 每个 robot 可独立配置。readEnabled 控制读取召回，writeEnabled 控制提取写入，互不制约。
 */
public class MemoryConfig {

    private boolean readEnabled = true;
    private boolean writeEnabled = true;
    private String baseDir = com.mola.cmd.proxy.app.utils.CmdProxyHome.pathOf("memory");
    private int extractIntervalTurns = 5;
    private int capacity = 2000;

    private int subClientTimeout = 120;

    /** 记忆隔离级别："workspace"（默认，同工作区共享）或 "robot"（按 robot name 隔离） */
    private String scope = "workspace";

    /** 记忆模块专用模型，为空时沿用主 robot 的 model */
    private String model;

    /** 记忆执行方式："model"（默认）或 "robot" */
    private String executionMode = "model";

    /** executionMode=robot 时使用的 Robot 名称 */
    private String robotName;

    // Dream（记忆整理）相关配置
    private boolean dreamEnabled = true;
    private int dreamMinHours = 24;
    private int dreamMinSessions = 5;

    private boolean dynamicRecallEnabled = true;
    public boolean isDynamicRecallEnabled() { return dynamicRecallEnabled; }
    public void setDynamicRecallEnabled(boolean value) { dynamicRecallEnabled = value; }

    private int recallTokenBudget = 2000;
    public int getRecallTokenBudget() { return recallTokenBudget; }
    public void setRecallTokenBudget(int value) { recallTokenBudget = value; }

    // Persisted so that explicitly choosing 10 after upgrading survives later restarts.
    private int recallPolicyVersion = 2;
    public int getRecallPolicyVersion() { return recallPolicyVersion; }
    public void setRecallPolicyVersion(int value) { recallPolicyVersion = value; }

    private int recallLimit = 20;
    public int getRecallLimit() { return recallLimit; }
    public void setRecallLimit(int value) { recallLimit = value; }

    public boolean isReadEnabled() { return readEnabled; }
    public void setReadEnabled(boolean readEnabled) { this.readEnabled = readEnabled; }

    public boolean isWriteEnabled() { return writeEnabled; }
    public void setWriteEnabled(boolean writeEnabled) { this.writeEnabled = writeEnabled; }

    /** 读或写任一开启则视为记忆系统启用 */
    public boolean isEnabled() { return readEnabled || writeEnabled; }

    public String getBaseDir() { return baseDir; }
    public void setBaseDir(String baseDir) { this.baseDir = baseDir; }

    public int getExtractIntervalTurns() { return extractIntervalTurns; }
    public void setExtractIntervalTurns(int extractIntervalTurns) { this.extractIntervalTurns = extractIntervalTurns; }

    public int getCapacity() { return capacity > 0 ? capacity : 2000; }
    public void setCapacity(int capacity) { this.capacity = capacity; }

    public int getSubClientTimeout() { return subClientTimeout; }
    public void setSubClientTimeout(int subClientTimeout) { this.subClientTimeout = subClientTimeout; }

    public String getScope() { return scope; }
    public void setScope(String scope) { this.scope = scope; }

    public boolean isRobotScope() { return "robot".equals(scope); }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public String getExecutionMode() { return executionMode; }
    public void setExecutionMode(String executionMode) { this.executionMode = executionMode; }

    public String getRobotName() { return robotName; }
    public void setRobotName(String robotName) { this.robotName = robotName; }

    public boolean isRobotExecution() { return "robot".equalsIgnoreCase(executionMode); }

    /** Robot 模式完整继承目标 Robot 的模型，不能再应用独立 model 覆盖。 */
    public String getExecutionModel() { return isRobotExecution() ? null : model; }

    public boolean isDreamEnabled() { return dreamEnabled; }
    public void setDreamEnabled(boolean dreamEnabled) { this.dreamEnabled = dreamEnabled; }

    public int getDreamMinHours() { return dreamMinHours; }
    public void setDreamMinHours(int dreamMinHours) { this.dreamMinHours = dreamMinHours; }

    public int getDreamMinSessions() { return dreamMinSessions; }
    public void setDreamMinSessions(int dreamMinSessions) { this.dreamMinSessions = dreamMinSessions; }

}
