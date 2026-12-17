package vip.mate.system.model;

public record PortalTool(String id, String name, String description, String category, String prompt, String url) {
    public PortalTool(String id, String name, String description, String category, String prompt) {
        this(id, name, description, category, prompt, null);
    }
}
