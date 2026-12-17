package main

import (
 "bytes"
 "encoding/json"
 "errors"
 "strings"
)

type container struct { kind, state byte; sensitive, allowClose bool }
// Streaming JSON field redaction. Keys, literal tokens and depth have fixed bounds.
type jsonRedactor struct {
 emit func([]byte); stack []container; root byte
 mode byte; escaped bool; unicode int; token []byte
 skip bool; skipDepth int; failed bool; out []byte
}
func newRedactor(emit func([]byte))*jsonRedactor{return &jsonRedactor{emit:emit,root:'v',out:make([]byte,0,4096)}}
func(r *jsonRedactor)flushOutput(){if len(r.out)>0{r.emit(r.out);r.out=r.out[:0]}}
func(r *jsonRedactor)output(b []byte){if r.skip{return};for len(b)>0{take:=4096-len(r.out);if take>len(b){take=len(b)};r.out=append(r.out,b[:take]...);b=b[take:];if len(r.out)==4096{r.flushOutput()}}}
func(r *jsonRedactor)state()byte{if len(r.stack)==0{return r.root};return r.stack[len(r.stack)-1].state}
func(r *jsonRedactor)setState(v byte){if len(r.stack)==0{r.root=v}else{r.stack[len(r.stack)-1].state=v}}
func(r *jsonRedactor)beginValue(){
 if len(r.stack)>0 {c:=&r.stack[len(r.stack)-1];if c.sensitive&&!r.skip {r.output([]byte("null"));r.skip=true;r.skipDepth=len(r.stack)};c.sensitive=false;c.allowClose=true}
 r.setState('c')
}
func(r *jsonRedactor)finishValue(){if r.skip&&len(r.stack)==r.skipDepth{r.skip=false}}
func secretKey(s string)bool{
 s=strings.ToLower(strings.NewReplacer("-","","_","").Replace(s))
 switch s{case "authorization","apikey","xapikey","accesskey","accesskeyid","secret","accesskeysecret","password","accesstoken","refreshtoken","credential","cookie","setcookie","token":return true};return false
}
func isHex(c byte)bool{return c>='0'&&c<='9'||c>='a'&&c<='f'||c>='A'&&c<='F'}
func(r *jsonRedactor)feed(input []byte)error{
 defer r.flushOutput()
 if r.failed{return errors.New("invalid capture JSON")}
 for offset:=0;offset<len(input); {
  // Ordinary string spans bypass per-byte output calls; escape and control
  // characters still pass through the same bounded parser below.
  if r.mode=='s'&&!r.escaped&&r.unicode==0 {
   end:=offset
   for end<len(input)&&input[end]!='"'&&input[end]!='\\'&&input[end]>=32 {end++}
   if end>offset {r.output(input[offset:end]);offset=end;if offset==len(input){break}}
  }
  b:=input[offset];offset++
  again:=true
  for again {
   again=false
   if r.mode=='s'||r.mode=='k' {
    if r.mode=='k' {r.token=append(r.token,b);if len(r.token)>4096 {r.failed=true;break}} else {r.output([]byte{b})}
    if r.unicode>0 {if !isHex(b){r.failed=true;break};r.unicode--;continue}
    if r.escaped {r.escaped=false;if b=='u'{r.unicode=4}else if !strings.ContainsRune("\"\\/bfnrt",rune(b)){r.failed=true};continue}
    if b=='\\'{r.escaped=true;continue}
    if b=='"' {
     if r.mode=='k' {
      var key string;if json.Unmarshal(r.token,&key)!=nil{r.failed=true;break}
      r.output(r.token);c:=&r.stack[len(r.stack)-1];c.state=':';c.sensitive=secretKey(key);r.token=nil
     }else{r.finishValue()};r.mode=0
    }else if b<32{r.failed=true};continue
   }
   if r.mode=='l' {
    if b==','||b==']'||b=='}'||b==' '||b=='\n'||b=='\r'||b=='\t' {
     if !json.Valid(r.token){r.failed=true;break};r.token=nil;r.mode=0;r.finishValue();again=true;continue
    }
    r.token=append(r.token,b);r.output([]byte{b});if len(r.token)>128{r.failed=true};continue
   }
   if b==' '||b=='\n'||b=='\r'||b=='\t'{r.output([]byte{b});continue}
   switch b {
   case '"':
    if r.state()=='k'{r.mode='k';r.token=[]byte{'"'}}else if r.state()=='v'{r.beginValue();r.mode='s';r.output([]byte{'"'})}else{r.failed=true}
   case '{','[':
    if r.state()!='v'||len(r.stack)>=64{r.failed=true;break};r.beginValue();r.output([]byte{b});state:=byte('v');if b=='{'{state='k'};r.stack=append(r.stack,container{kind:b,state:state,allowClose:true})
   case '}',']':
    if len(r.stack)==0{r.failed=true;break};c:=r.stack[len(r.stack)-1];expected:=byte('{');if b==']'{expected='['};if c.kind!=expected||!c.allowClose||(c.state!='c'&&c.state!='k'&&c.state!='v'){r.failed=true;break};r.output([]byte{b});r.stack=r.stack[:len(r.stack)-1];r.finishValue()
   case ':':if r.state()!=':'{r.failed=true}else{r.setState('v');r.output([]byte{b})}
   case ',':
    if len(r.stack)==0||r.state()!='c'{r.failed=true;break};c:=&r.stack[len(r.stack)-1];c.state='v';if c.kind=='{'{c.state='k'};c.allowClose=false;r.output([]byte{b})
   default:
    if r.state()!='v'{r.failed=true;break};r.beginValue();r.mode='l';r.token=[]byte{b};r.output([]byte{b})
   }
  }
  if r.failed{return errors.New("invalid capture JSON")}
 }
 return nil
}
func(r *jsonRedactor)finish()error{
 defer r.flushOutput()
 if r.mode=='l' {if !json.Valid(r.token){r.failed=true};r.mode=0;r.token=nil;r.finishValue()}
 if r.failed||r.mode!=0||len(r.stack)!=0||r.root!='c'||r.skip{return errors.New("incomplete capture JSON")};return nil
}
// SSE captures retain complete lines; only JSON data and standard framing are supported.
type sseRedactor struct{emit func([]byte);line []byte;failed bool}
func(s *sseRedactor)feed(input []byte)error{
 for _,b:=range input{s.line=append(s.line,b);if len(s.line)>65536{s.failed=true;return errors.New("SSE line exceeds capture bound")};if b=='\n'{if err:=s.flush();err!=nil{return err}}};return nil
}
func(s *sseRedactor)flush()error{
 line:=s.line;s.line=nil
 if bytes.HasPrefix(line,[]byte("data:")) {
  payload:=bytes.TrimSpace(line[5:]);if bytes.Equal(payload,[]byte("[DONE]")){s.emit(line);return nil}
  var out bytes.Buffer;r:=newRedactor(func(b []byte){out.Write(b)})
  if r.feed(payload)!=nil||r.finish()!=nil{s.failed=true;return errors.New("unsupported SSE data")}
  s.emit([]byte("data: "));s.emit(out.Bytes());s.emit([]byte("\n"));return nil
 }
 trim:=bytes.TrimSpace(line)
 if len(trim)==0||trim[0]==':'||bytes.HasPrefix(trim,[]byte("event:"))||bytes.HasPrefix(trim,[]byte("id:"))||bytes.HasPrefix(trim,[]byte("retry:")){s.emit(line);return nil}
 s.failed=true;return errors.New("unsupported SSE framing")
}
func(s *sseRedactor)finish()error{if s.failed{return errors.New("incomplete SSE capture")};if len(s.line)>0{return s.flush()};return nil}
