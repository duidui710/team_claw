import {computed,ref} from 'vue';
import {api,refreshCsrf,command} from './api';
export const user=ref<{userId:string,username?:string,authorities:string[]}|null>(null);
export const isAdmin=computed(()=>user.value?.authorities.includes('ROLE_PLATFORM_ADMIN')||false);
export const marketUpdatesChannel = 'ciic-capability-market';
export function announceMarketUpdate(capabilityId?: string){
 if(typeof BroadcastChannel==='undefined')return;
 const channel=new BroadcastChannel(marketUpdatesChannel);
 channel.postMessage(capabilityId ? {type:'trial-changed',capabilityId} : 'publication-changed');
 channel.close();
}
export function subscribeMarketUpdates(refresh: (capabilityId?: string) => void): () => void {
 if (typeof BroadcastChannel === 'undefined') return () => {};
 const channel = new BroadcastChannel(marketUpdatesChannel);
 channel.onmessage = event => {
  if (event.data === 'publication-changed') refresh();
  else if (event.data?.type==='trial-changed' && typeof event.data.capabilityId==='string') refresh(event.data.capabilityId);
 };
 return () => channel.close();
}
export const toast=ref('');let timer:ReturnType<typeof setTimeout>;
export function notify(message:string){toast.value=message;clearTimeout(timer);timer=setTimeout(()=>toast.value='',4000)}
export async function loadIdentity(){try{user.value=await api('/me',{quietUnauthorized:true})}catch{user.value=null}}
export async function login(username:string,password:string){await api('/auth/login',{method:'POST',body:{username,password}});await refreshCsrf();await loadIdentity()}
export async function logout(){await command('/auth/logout');user.value=null;location.hash='/login'}
