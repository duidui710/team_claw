package com.ciic.platform;

import java.net.URI;
import java.util.*;

/** The stock two-endpoint route shape; separates the mounted prefix from the public GET URL. */
record LegacyMcpRoute(String publicPrefix,String upstreamPrefix,String sseSuffix) {
 private static final String ROOT="/mcp-servers/";

 static LegacyMcpRoute forPublication(String name,String upstreamSsePath,String nativeSuffix){
  if(name==null||!name.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")||!safePath(upstreamSsePath)
    ||!safePath(nativeSuffix)||nativeSuffix.equals("/")||!upstreamSsePath.endsWith(nativeSuffix))throw invalid();
  String prefix=upstreamSsePath.substring(0,upstreamSsePath.length()-nativeSuffix.length());
  var result=read(ROOT+name,prefix.isEmpty()?"/":prefix,upstreamSsePath);
  if(result.isEmpty()||!result.get().sseSuffix().equals(nativeSuffix))throw invalid();
  return result.get();
 }

 static Optional<LegacyMcpRoute> read(String publicPrefix,Object upstreamPrefix,Object upstreamSsePath){
  if(!safePath(publicPrefix)||!publicPrefix.startsWith(ROOT)||publicPrefix.endsWith("/")
      ||!safePath(upstreamPrefix)||!safePath(upstreamSsePath))return Optional.empty();
  String base=((String)upstreamPrefix).replaceFirst("/+$","");
  if(!((String)upstreamSsePath).startsWith(base+"/"))return Optional.empty();
  String suffix=((String)upstreamSsePath).substring(base.length());
  if(suffix.equals("/")||!safePath(publicPrefix+suffix))return Optional.empty();
  return Optional.of(new LegacyMcpRoute(publicPrefix,base.isEmpty()?"/":base,suffix));
 }

 String publicSsePath(){return publicPrefix+sseSuffix;}

 /** Domain and upstream identity are supplied by the native publication boundary, not taken from the SSE response. */
 Map<String,Object> annotations(List<String> domains){
  return Map.ofEntries(Map.entry("higress.io/mcp-server","true"),
    Map.entry("higress.io/mcp-server-match-rule-domains",domains.isEmpty()?"*":String.join(",",domains)),
    Map.entry("higress.io/mcp-server-match-rule-type","prefix"),
    Map.entry("higress.io/mcp-server-match-rule-value",publicPrefix),
    Map.entry("higress.io/mcp-server-upstream-type","sse"),
    Map.entry("higress.io/mcp-server-upstream-transport-type","sse"),
    Map.entry("higress.io/mcp-server-enable-path-rewrite","true"),
    Map.entry("higress.io/mcp-server-path-rewrite-prefix",upstreamPrefix),
    Map.entry("higress.io/enable-rewrite","true"),
    Map.entry("higress.io/rewrite-path",upstreamPrefix),
    // SQL reservations and Market exact paths are also case sensitive.
    Map.entry("higress.io/ignore-path-case","false"));
 }

 static URI messageTarget(URI origin,String prefix,String entry,String value){
  if(!origin(origin)||!("".equals(prefix)||safePath(prefix)&&!prefix.endsWith("/"))||!safePath(entry)||!entry.startsWith(prefix+"/")
    ||value==null||value.length()>2048||value.startsWith("//")||value.chars().anyMatch(c->c<33||c>126||c=='\\'||c=='#'))throw invalidTarget();
  URI candidate;
  try{candidate=URI.create(value);}catch(IllegalArgumentException bad){throw invalidTarget();}
  if(candidate.isOpaque()||candidate.getRawUserInfo()!=null||candidate.getRawFragment()!=null
    ||candidate.isAbsolute()&&(!origin.getScheme().equals(candidate.getScheme())||!origin.getRawAuthority().equals(candidate.getRawAuthority()))
    ||!candidate.isAbsolute()&&candidate.getRawAuthority()!=null)throw invalidTarget();
  String path=candidate.getRawPath(),query=candidate.getRawQuery();
  if(!safePath(path)||!path.startsWith(prefix+"/")||path.equals(prefix+"/")||path.equals(entry)
    ||query!=null&&(query.isEmpty()||candidate.getQuery().chars().anyMatch(c->c<32||c==127||c=='\\')))throw invalidTarget();
  // Rebuild from the configured origin even when the event uses an accepted absolute URL.
  return origin.resolve(path+(query==null?"":"?"+query));
 }

 static boolean origin(URI uri){
  return uri!=null&&("http".equals(uri.getScheme())||"https".equals(uri.getScheme()))&&uri.getHost()!=null
   &&uri.getRawUserInfo()==null&&uri.getRawQuery()==null&&uri.getRawFragment()==null
   &&"".equals(uri.getRawPath())&&uri.getPort()!=0&&uri.getPort()<=65535;
 }
 private static IllegalArgumentException invalidTarget(){
  return new IllegalArgumentException("Legacy MCP endpoint is outside the verified route");
 }

 static boolean safePath(Object value){
  return value instanceof String path&&path.length()<=256&&path.matches("/[A-Za-z0-9/._~-]*")&&!path.contains("//")
   &&Arrays.stream(path.split("/",-1)).noneMatch(p->p.equals(".")||p.equals(".."));
 }
 private static ApiException invalid(){
  return new ApiException(422,"INVALID_LEGACY_MCP_ROUTE","旧版 MCP 上游地址须以网关声明的 SSE 路径结尾，且公开服务名和路径须可准确识别");
 }
}
