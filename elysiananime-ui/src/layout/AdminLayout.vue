<template>
  <div class="app-wrapper">
    <admin-header/>

    <div class="app-body">
      <el-aside :width="asideWidth" class="app-sidebar">
        <nav-menu class="app-sidebar__menu"/>
      </el-aside>

      <div class="app-content">
        <admin-tab/>
        <el-main class="app-main">
          <router-view v-slot="{ Component }">
            <transition name="page-fade" mode="out-in">
              <keep-alive :include="keepAliveNames">
                <component :is="Component" :key="viewKey"/>
              </keep-alive>
            </transition>
          </router-view>
        </el-main>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {useRoute} from "vue-router";
import NavMenu from "./modules/NavMenu.vue";
import AdminHeader from "./modules/AdminHeader.vue";
import AdminTab from "./modules/AdminTab.vue";
import {useStore} from "@/store";

const store = useStore();
const route = useRoute();

/** 侧边栏宽度：折叠时 64px（Element Plus 折叠菜单的标准宽度） */
const asideWidth = computed(() => store.state.isCollapseMenu ? '64px' : '220px');

/**
 * 页面 key：路径 + 刷新计数。
 * 只用 path 不用 fullPath，避免切换集数（query 变化）时整页重建播放器；
 * 刷新计数变化则会重建当前页。
 */
const viewKey = computed(() => `${route.path}#${store.state.refreshKey}`);

// 生产构建下异步组件名不能只靠文件名推断，每个路由组件必须 defineOptions({name})
const keepAliveNames = computed(() =>
    (route.matched
        .map(item => item.components?.default?.name)
        .filter((name): name is string => !!name && route.meta?.keepAlive !== false))
);
</script>

<style scoped>
.app-wrapper {
  display: flex;
  flex-direction: column;
  height: 100vh;
  overflow: hidden;
  background: var(--ea-bg, #F6F7FB);
}

.app-body {
  flex: 1;
  display: flex;
  min-height: 0;
}

/* 宽度过渡放在容器上，菜单宽度跟随 100%，避免 el-menu 自身折叠动画与容器不同步造成的抖动 */
.app-sidebar {
  height: 100%;
  overflow: hidden;
  border-right: 1px solid var(--ea-border, #EDEFF5);
  background: var(--el-menu-bg-color, #fff);
  transition: width .28s cubic-bezier(.4, 0, .2, 1);
  will-change: width;
}

.app-sidebar__menu {
  height: 100%;
  overflow-x: hidden;
  overflow-y: auto;
}

.app-content {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.app-main {
  flex: 1;
  min-height: 0;
  padding: 16px 20px;
  overflow: auto;
}

/* 页面切换：轻量上浮淡入，比原来的横向位移更克制 */
.page-fade-enter-active {
  transition: opacity .22s ease, transform .22s ease;
}

.page-fade-leave-active {
  transition: opacity .14s ease;
}

.page-fade-enter-from {
  opacity: 0;
  transform: translateY(8px);
}

.page-fade-leave-to {
  opacity: 0;
}
</style>
