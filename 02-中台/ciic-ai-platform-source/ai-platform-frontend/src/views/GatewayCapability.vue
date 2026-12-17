<script setup lang="ts">
import {onMounted} from 'vue';import {useRoute,useRouter} from 'vue-router';
const route=useRoute(),router=useRouter();onMounted(()=>router.replace('/capabilities/'+route.params.id));
</script><template><p>正在打开能力详情…</p></template>
