package com.mola.cmd.proxy.app.acp.memory.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 单条记忆的数据模型，同时用于索引和明细。
 */
public class MemoryEntry {

    private String id;
    private String type;        // user | feedback | project | reference
    private String title;
    private String summary;
    private String detail;      // 明细内容（仅写入明细文件时使用）
    private String file;        // 明细文件绝对路径
    private List<String> tags = new ArrayList<>();
    private String createdAt;
    private String updatedAt;
    private List<String> sessionRefs = new ArrayList<>(); // MCP session_ref，仅存于明细
    private String lastAccessedAt;
    private int accessCount;
    private List<String> relatedSkills = new ArrayList<>();

    private String sourceType = "LEGACY";
    public String getSourceType() { return sourceType; }
    public void setSourceType(String value) { sourceType = value; }

    private long revision = 1;
    public long getRevision() { return revision; }
    public void setRevision(long value) { revision = value; }


    private String retention = null;
    public String getRetention() { return retention; }
    public void setRetention(String value) { retention = value; }

    private int importance = 0;
    public boolean isPinned() { return "PINNED".equals(retention); }
    public int getImportance() {
        if (importance > 0) return importance;
        if ("user".equals(type) || "feedback".equals(type)) return 85;
        return "reference".equals(type) ? 65 : 50;
    }
    public void initializePolicy() {
        importance = getImportance();
        if (retention == null) retention = importance >= 65 ? "PERSISTENT" : "NORMAL";
    }
    public void setImportance(int value) { importance = value; }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }

    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }

    public String getFile() { return file; }
    public void setFile(String file) { this.file = file; }

    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags; }

    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }

    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }

    public List<String> getSessionRefs() { return sessionRefs; }
    public void setSessionRefs(List<String> sessionRefs) { this.sessionRefs = sessionRefs; }

    public String getLastAccessedAt() { return lastAccessedAt; }
    public void setLastAccessedAt(String lastAccessedAt) { this.lastAccessedAt = lastAccessedAt; }

    public int getAccessCount() { return accessCount; }
    public void setAccessCount(int accessCount) { this.accessCount = accessCount; }

    public List<String> getRelatedSkills() { return relatedSkills; }
    public void setRelatedSkills(List<String> relatedSkills) { this.relatedSkills = relatedSkills; }
}
