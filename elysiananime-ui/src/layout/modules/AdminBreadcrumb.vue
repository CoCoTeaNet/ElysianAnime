<template>
  <el-breadcrumb class="app-breadcrumb" separator="/">
    <el-breadcrumb-item
        v-for="(item, index) in items"
        :key="item.path"
        :to="index < items.length - 1 ? {path: item.path} : undefined">
      {{ item.title }}
    </el-breadcrumb-item>
  </el-breadcrumb>
</template>

<script setup lang="ts">
import {computed} from "vue";
import {useRoute} from "vue-router";

const route = useRoute();

/**
 * 只取带标题的匹配路由，并跳过布局根（/admin 的「后台管理」），
 * 避免面包屑第一层永远是同一个无信息量的词。
 */
const items = computed(() =>
    route.matched
        .filter((item, index) => index > 0 && !!item.meta?.title)
        .map(item => ({path: item.path, title: String(item.meta.title)}))
);
</script>

<style scoped>
.app-breadcrumb {
  font-size: 13px;
}

.app-breadcrumb :deep(.el-breadcrumb__inner) {
  color: var(--ea-text-2, #6B7280);
  font-weight: 400;
}

.app-breadcrumb :deep(.el-breadcrumb__inner.is-link:hover) {
  color: var(--el-color-primary);
}

.app-breadcrumb :deep(.el-breadcrumb__item:last-child .el-breadcrumb__inner) {
  color: var(--ea-text-1, #1F2329);
  font-weight: 500;
}
</style>
