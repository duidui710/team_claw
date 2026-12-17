package vip.mate.system.model;

public record PortalLink(String id, String name, String icon, String tooltip, String url,
                         boolean newTab, boolean adminOnly, boolean enabled) { }
