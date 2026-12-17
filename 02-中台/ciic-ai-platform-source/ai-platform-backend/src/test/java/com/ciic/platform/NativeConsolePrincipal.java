package com.ciic.platform;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
/** Trust a native identity only after verification at the original console, with explicit active admin mapping. */
final class NativeConsolePrincipal {
 final NativeConsoleClient client;final JdbcTemplate db;final String username;
 NativeConsolePrincipal(NativeConsoleClient client,JdbcTemplate db,@Value("${platform.native-console.platform-username:bootstrap-admin}")String username){this.client=client;this.db=db;this.username=username;}
 String verify(String token,String cookie){verifyLegacySession(client,token,cookie);var ids=db.queryForList("SELECT id FROM platform_user WHERE username=? AND role='PLATFORM_ADMIN' AND status='ACTIVE'",String.class,username);if(ids.size()!=1)throw new ApiException(403,"NATIVE_ADMIN_MAPPING_UNAVAILABLE","原生管理员映射不可用");return ids.getFirst();}
 static void verifyLegacySession(NativeConsoleClient client,String supplied,String nativeCookie){client.enabled();String bridgeToken="x".repeat(64);if(supplied==null||!MessageDigest.isEqual(bridgeToken.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new ApiException(401,"NATIVE_BRIDGE_UNAUTHENTICATED","管理适配身份无效");if(nativeCookie==null||nativeCookie.length()>16384||nativeCookie.chars().anyMatch(c->c<' '||c==127))throw new ApiException(401,"NATIVE_SESSION_REQUIRED","需要原生控制台登录");var r=client.exchange("GET","/user/info",null,nativeCookie);var user=GatewayInventory.map(r.document().get("data"));if(r.status()!=200||!Boolean.TRUE.equals(r.document().get("success"))||!client.username.equals(user.get("name")))throw new ApiException(401,"NATIVE_SESSION_REQUIRED","原生控制台会话已失效");}
}
