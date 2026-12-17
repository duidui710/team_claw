package com.ciic.platform;
/** Bounded native API read/conditional-write probe against the fixed isolated resource. */
public final class NativeCaptureReadReview {
 public static void main(String[] args) {
  try {
   var adapter=new NativeCaptureConfiguration(true,"http://127.0.0.1:18874");var observation=adapter.read();
   var plan=new CapturePlans().preview(java.util.List.of(new CapturePlans.Binding("model_2","/model",CapturePlans.Protocol.MODEL)));
   var desired=adapter.desired(observation,plan,"native-smoke-review");adapter.replace(observation,desired);
   if(!adapter.matches(adapter.read(),observation.uid(),adapter.digest(desired)))throw new IllegalStateException("Native readback mismatch");
   try{adapter.replace(observation,desired);throw new IllegalStateException("Stale version accepted");}
   catch(ApiException expected){if(!"NATIVE_VERSION_CONFLICT".equals(expected.code))throw expected;}
   System.out.println("Native read, conditional patch, exact readback and stale version rejection passed");
  }
  catch(ApiException e){System.out.println("Native read failed; status="+e.status+" code="+e.code);System.exit(1);}
 }
}
