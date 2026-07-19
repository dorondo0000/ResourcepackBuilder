package dev.test.resourcepackbuilder;

import java.util.UUID;

public final class PackMetadata {
    private final String name;
    private UUID uuid;
    private String sha1;
    private long size;
    private long builtAt;
    private String dropboxPath;
    private String dropboxUrl;

    public PackMetadata(String name) {
        this.name = name;
        this.uuid = UUID.randomUUID();
        this.sha1 = "";
        this.dropboxPath = "";
        this.dropboxUrl = "";
    }

    public String name() { return name; }
    public UUID uuid() { return uuid; }
    public void uuid(UUID uuid) { this.uuid = uuid; }
    public String sha1() { return sha1; }
    public void sha1(String sha1) { this.sha1 = sha1 == null ? "" : sha1; }
    public long size() { return size; }
    public void size(long size) { this.size = size; }
    public long builtAt() { return builtAt; }
    public void builtAt(long builtAt) { this.builtAt = builtAt; }
    public String dropboxPath() { return dropboxPath; }
    public void dropboxPath(String value) { this.dropboxPath = value == null ? "" : value; }
    public String dropboxUrl() { return dropboxUrl; }
    public void dropboxUrl(String value) { this.dropboxUrl = value == null ? "" : value; }
}
