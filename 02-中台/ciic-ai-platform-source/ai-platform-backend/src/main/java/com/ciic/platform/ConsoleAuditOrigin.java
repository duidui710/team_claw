package com.ciic.platform;
/** Scoped only after the original console session and the private management bridge are verified. */
final class ConsoleAuditOrigin implements AutoCloseable {
 record Origin(String source,String principal){}
 private static final ThreadLocal<Origin> CURRENT=new ThreadLocal<>();
 private final Origin previous;
 private ConsoleAuditOrigin(String principal){previous=CURRENT.get();CURRENT.set(new Origin("HIGRESS_CONSOLE",principal));}
 static ConsoleAuditOrigin nativeConsole(String principal){return new ConsoleAuditOrigin(principal);}
 static Origin current(){var value=CURRENT.get();return value==null?new Origin("PLATFORM_API",null):value;}
 @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
}
