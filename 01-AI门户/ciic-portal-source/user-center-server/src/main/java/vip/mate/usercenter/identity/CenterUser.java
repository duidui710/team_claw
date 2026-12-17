package vip.mate.usercenter.identity;

public record CenterUser(String id, String sourceSystem, String personCode, String loginName,
                         String displayName, String email, String category, boolean active,
                         boolean deleted, boolean locked, Long sourceVersion,
                         long stateVersion, long credentialEpoch) {
    public boolean effective() { return active && !deleted && !locked; }
}
