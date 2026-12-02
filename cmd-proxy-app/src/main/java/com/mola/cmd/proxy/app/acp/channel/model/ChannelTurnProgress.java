package com.mola.cmd.proxy.app.acp.channel.model;

public enum ChannelTurnProgress {
    QUEUED(false),
    RUNNING(false),
    COMPLETED(true),
    FAILED(true),
    CANCELLED(true);

    private final boolean terminal;

    ChannelTurnProgress(boolean terminal) {
        this.terminal = terminal;
    }

    public boolean isTerminal() { return terminal; }
}
