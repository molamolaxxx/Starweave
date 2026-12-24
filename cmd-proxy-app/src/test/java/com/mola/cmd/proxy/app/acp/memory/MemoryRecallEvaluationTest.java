package com.mola.cmd.proxy.app.acp.memory;

import com.mola.cmd.proxy.app.acp.acpclient.MemoryPromptState;
import com.mola.cmd.proxy.app.acp.memory.model.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic stress fixture, no access to the operator's memory directories. */
public class MemoryRecallEvaluationTest {
    @Test public void commonTermsAndMixedIdentifiersAtCapacity() {
        MemoryIndex index = new MemoryIndex();
        for (int i = 0; i < 2000; i++) {
            MemoryEntry e = new MemoryEntry();
            e.setId("item-" + i);
            e.setTitle("会话配置与模型更新 " + i);
            e.setSummary("任务处理失败后检查当前系统配置及操作时间");
            e.setTags(Arrays.asList("项目设置", "会话"));
            index.getMemories().add(e);
        }
        MemoryEntry target = index.getMemories().get(1999);
        target.setTitle("会话恢复与持久化");
        target.setSummary("使用 thread/resume 恢复已有会话");
        MemoryRetriever retriever = new MemoryRetriever(index);
        MemoryAssociations associations = new MemoryAssociations(
                new MemoryFileStore(".",null,false), java.nio.file.Paths.get("fixture/MEMORY_INDEX.json"),
                index.getMemories(), null);
        MemoryPromptState state = new MemoryPromptState();
        long[] times = new long[100];
        for (int i = -20; i < times.length; i++) {
            long start = System.nanoTime();
            List<MemoryEntry> rows = retriever.rank("会话恢复失败 thread/resume", associations,
                    state, false, new MemoryRecallDiagnostics());
            if (i >= 0) times[i] = System.nanoTime() - start;
            assertEquals(Collections.singletonList(target),rows);
        }
        Arrays.sort(times);
        System.out.println("Memory automatic ranking size=2000 warm p95 ms=" + times[94]/1e6);
    }
}
