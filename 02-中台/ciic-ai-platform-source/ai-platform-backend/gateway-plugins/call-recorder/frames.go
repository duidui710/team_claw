package main
import("crypto/aes";"crypto/cipher";"crypto/rand";"crypto/sha256";"encoding/base64";"encoding/hex";"fmt";"encoding/json";"strings")
const framePrefix="PLATFORM_CAPTURE_V1|"
func encodeFrames(key []byte,event any)([]string,error){
 raw,err:=json.Marshal(event);if err!=nil{return nil,err};if len(raw)>1048576{return nil,fmt.Errorf("capture event too large")}
 block,err:=aes.NewCipher(key);if err!=nil{return nil,err};gcm,err:=cipher.NewGCM(block);if err!=nil{return nil,err}
 nonce:=make([]byte,gcm.NonceSize());if _,err=rand.Read(nonce);err!=nil{return nil,err}
 encrypted:=gcm.Seal(nil,nonce,raw,[]byte("platform-capture-v1"))
 wire:=base64.StdEncoding.EncodeToString(nonce)+"."+base64.StdEncoding.EncodeToString(encrypted)
 sum:=sha256.Sum256([]byte(wire));id:=hex.EncodeToString(sum[:]);count:=(len(wire)+11999)/12000
 result:=make([]string,0,count);for i:=0;i<count;i++{end:=(i+1)*12000;if end>len(wire){end=len(wire)};result=append(result,fmt.Sprintf("%s%s|%d|%d|%s",framePrefix,id,i,count,wire[i*12000:end]))};return result,nil
}
func decodeWire(key []byte,wire string)([]byte,error){
 p:=strings.SplitN(wire,".",2);if len(p)!=2{return nil,fmt.Errorf("invalid frame")}
 nonce,err:=base64.StdEncoding.DecodeString(p[0]);if err!=nil{return nil,err};data,err:=base64.StdEncoding.DecodeString(p[1]);if err!=nil{return nil,err}
 block,err:=aes.NewCipher(key);if err!=nil{return nil,err};gcm,err:=cipher.NewGCM(block);if err!=nil{return nil,err};if len(nonce)!=gcm.NonceSize(){return nil,fmt.Errorf("invalid nonce")};return gcm.Open(nil,nonce,data,[]byte("platform-capture-v1"))
}
