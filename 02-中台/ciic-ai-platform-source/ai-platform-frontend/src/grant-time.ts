import {onUnmounted,ref} from 'vue';

export function useGrantTime(){
 const now=ref(Date.now());
 const clock=setInterval(()=>{now.value=Date.now()},1000);
 onUnmounted(()=>clearInterval(clock));
 return now;
}

export function grantTimeRestriction(grant:{state:string;validFrom?:string;expiresAt?:string},now:number){
 if(grant.state!=='ACTIVE')return '';
 if(grant.validFrom&&now<Date.parse(grant.validFrom))return '尚未到生效时间';
 if(grant.expiresAt&&now>=Date.parse(grant.expiresAt))return '授权已到期';
 return '';
}
