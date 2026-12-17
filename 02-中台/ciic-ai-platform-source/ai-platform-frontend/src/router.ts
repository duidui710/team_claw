import {onSessionLost} from './api';
import {createRouter,createWebHashHistory} from 'vue-router';import {user,loadIdentity,isAdmin} from './state';
import Market from './views/Market.vue';import Login from './views/Login.vue';
const router=createRouter({history:createWebHashHistory(),routes:[{path:'/',redirect:'/market'},{path:'/login',component:Login,meta:{title:'登录',public:true}},{path:'/market',component:Market,meta:{title:'AI能力市场'}},{path:'/capabilities/:id',component:()=>import('./views/Capability.vue'),meta:{title:'能力详情'}},{path:'/gateway-capabilities/:id',redirect:to=>'/capabilities/'+to.params.id},{path:'/applications',component:()=>import('./views/Applications.vue'),meta:{title:'我的应用'}},{path:'/applications/:id',component:()=>import('./views/Application.vue'),meta:{title:'应用详情'}},{path:'/observations',component:()=>import('./views/Observations.vue'),meta:{title:'调用与用量'}},{path:'/calls/:id',component:()=>import('./views/Call.vue'),meta:{title:'调用详情'}},{path:'/calls/:id/session',component:()=>import('./views/CallSession.vue'),meta:{title:'会话调用'}},{path:'/manage/:id?',component:()=>import('./views/Manage.vue'),meta:{title:'能力管理'}},{path:'/upstreams',component:()=>import('./views/Upstreams.vue'),meta:{title:'上游服务管理'}},{path:'/reviews',component:()=>import('./views/Reviews.vue'),meta:{title:'申请与审核'}},{path:'/trial/:cap/:iface',component:()=>import('./views/Trial.vue'),meta:{title:'接口试用'}},{path:'/manage/:cap/trial/:iface',alias:'/trial-config/:cap/:iface',component:()=>import('./views/TrialConfig.vue'),meta:{title:'试用配置'}},{path:'/admin/resources',alias:'/admin/gateway',component:()=>import('./views/GatewayAdministration.vue'),meta:{title:'服务与运行设置',admin:true}},{path:'/admin',component:()=>import('./views/Admin.vue'),meta:{title:'平台管理',admin:true}},{path:'/:pathMatch(.*)*',redirect:'/market'}],scrollBehavior:()=>({top:0})});

function loginLocation(path: string) {
  return {path:'/login', query:{redirect:path}};
}

let checked = false;
router.beforeEach(async to => {
  if (!checked) {
    await loadIdentity();
    checked = true;
  }
  if (!to.meta.public && !user.value) return loginLocation(to.fullPath);
  if (to.meta.admin && !isAdmin.value) return '/market';
  if (to.path === '/login' && user.value) return '/market';
});

onSessionLost(() => {
  user.value = null;
  const from = router.currentRoute.value;
  if (from.path !== '/login') void router.replace(loginLocation(from.fullPath));
});

export default router;
