package com.ciic.platform;

import java.util.regex.Pattern;

/** Market governance plugins share one Higress direct DNS registry. */
final class GovernanceRedisRegistry {
 private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");
 private static final Pattern DNS_SUFFIX = Pattern.compile("[A-Za-z]{2,63}");

 private GovernanceRedisRegistry() {}

 static boolean validDnsHost(String host) {
  if (host == null || host.length() > 253) return false;
  String[] labels = host.split("\\.", -1);
  if (labels.length < 2 || !DNS_SUFFIX.matcher(labels[labels.length - 1]).matches()) return false;
  for (String label : labels) if (!LABEL.matcher(label).matches()) return false;
  return true;
 }

 static void requireConfigured(CapabilityNativeAdapter adapter, String code) {
  if (!validDnsHost(adapter.limitRedisHost) || adapter.limitRedisPort < 1 || adapter.limitRedisPort > 65535
      || adapter.limitRedisPassword == null || adapter.limitRedisPassword.isBlank()) {
   throw new ApiException(503, code, "治理 Redis 需要可解析的私有 DNS 域名、有效端口和密码；不要直接填写 IP 地址");
  }
 }
}
