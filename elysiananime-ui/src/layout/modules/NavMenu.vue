<template>
  <el-menu
      class="nav-menu"
      :default-active="menuState.defaultActive"
      :default-openeds="menuState.defaultOpened"
      :collapse="store.state.isCollapseMenu"
      :collapse-transition="false"
      :unique-opened="true">
    <!-- 菜单渲染 -->
    <child-menu :menu-list="store.state.userInfo.menuList"/>
  </el-menu>
</template>

<script setup lang="ts">
import {useStore} from "@/store";
import {updateCollapseMenu} from "@/store";
import {useRoute} from "vue-router";
import {computed, onMounted, ref, watch} from "vue";
import ChildMenu from "@/layout/modules/ChildMenu.vue";
import {useWindowSize} from "@vueuse/core";

const store = useStore();
const route = useRoute();
const {width} = useWindowSize();

/** 窄屏阈值：低于此宽度自动折叠 */
const NARROW_WIDTH = 1200;
const narrow = ref(false);

/** 只在跨越阈值时自动切换，避免用户手动收起后调整窗口被强行展开 */
const syncCollapseByWidth = (w: number) => {
    const isNarrow = w <= NARROW_WIDTH;
    if (isNarrow !== narrow.value) {
        narrow.value = isNarrow;
        updateCollapseMenu(isNarrow);
    }
};

onMounted(() => {
    narrow.value = width.value <= NARROW_WIDTH;
    updateCollapseMenu(narrow.value);
});

watch(width, (w) => syncCollapseByWidth(w));

/**
 * 根据路由路径动态设置当前菜单的状态
 */
const menuState = computed(() => {
    const path = route.path;
    const routes = store.state.userInfo.menuList;
    let state = {defaultOpened: [""], defaultActive: ""};
    if (routes) {
        let stack: Array<string> = [];
        for (let i in routes) {
            let menu = routes[i];
            let len = stack.length;
            dfs(menu, path, stack);
            if (!menu.id) {
                console.error('路由配置错误，请检查菜单路径');
            }
            if (len < stack.length) {
                // 默认打开的页面
                state.defaultOpened = [routes[i].id + ''];
                break;
            }
            if (path === menu.routerPath) {
                stack.push(menu.id + '');
            }
        }
        if (stack.length > 0) {
            state.defaultActive = stack[0];
        }
    }
    return state;
});

const dfs = (root: MenuModel, path: string, stack: Array<string>) => {
    if (root.children) {
        for (let i in root.children) {
            let r = root.children[i];
            if (path === r.routerPath) {
                stack.push(r.id + '');
                return;
            }
            dfs(r, path, stack);
            if (stack.length > 0) {
                return;
            }
        }
    }
}
</script>

<style scoped lang="css">
.nav-menu {
  width: 100%;
  border-right: none;
  background: transparent;
  padding-top: 6px;
  /* 比 Element Plus 默认 56px 更紧凑，一屏能多放几项 */
  --el-menu-item-height: 46px;
  --el-menu-sub-item-height: 42px;
}

/* 折叠态 el-menu 默认写死 64px，这里改成跟随容器，宽度过渡才连贯 */
.nav-menu.el-menu--collapse {
  width: 100%;
}

/* 折叠动画期间文字会被容器裁切，禁止换行以免抖动 */
.nav-menu :deep(.el-menu-item),
.nav-menu :deep(.el-sub-menu__title) {
  white-space: nowrap;
}
</style>
