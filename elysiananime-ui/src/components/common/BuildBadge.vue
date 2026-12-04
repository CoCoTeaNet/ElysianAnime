<template>
  <el-popover placement="bottom-end" :width="300" trigger="click">
    <template #reference>
      <span class="build-badge" :class="{'is-light': light}" :title="`构建于 ${buildInfo.time}`">
        <span class="build-badge__version">{{ shortVersion(buildInfo.version) }}</span>
        <span class="build-badge__commit">{{ buildInfo.commit }}</span>
      </span>
    </template>
    <el-descriptions :column="1" size="small" border>
      <el-descriptions-item label="版本">{{ buildInfo.version }}</el-descriptions-item>
      <el-descriptions-item label="提交">{{ buildInfo.commit }}</el-descriptions-item>
      <el-descriptions-item label="构建时间">{{ buildInfo.time }}</el-descriptions-item>
    </el-descriptions>
    <p class="build-badge__hint">
      这里的版本/时间与你发布的构建不一致，说明前端资源没更新或被浏览器缓存。
    </p>
  </el-popover>
</template>

<script setup lang="ts">
import {buildInfo, shortVersion} from "@/utils/build-info";

/**
 * 深色背景（登录页）用 is-light 提高对比度
 */
defineProps<{ light?: boolean }>();
</script>

<style scoped>
.build-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 7px;
  border-radius: 10px;
  font-size: 11px;
  line-height: 18px;
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
  cursor: pointer;
  user-select: none;
  white-space: nowrap;
  transition: color .2s, border-color .2s;
}

.build-badge:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-5);
}

.build-badge__commit {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  color: var(--el-text-color-placeholder);
}

.build-badge__commit:before {
  content: "·";
  margin-right: 4px;
}

/* 登录页是深色背景，用半透明白 */
.build-badge.is-light {
  color: rgba(255, 255, 255, .82);
  background: rgba(255, 255, 255, .12);
  border-color: rgba(255, 255, 255, .25);
}

.build-badge.is-light .build-badge__commit {
  color: rgba(255, 255, 255, .55);
}

.build-badge__hint {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--el-text-color-secondary);
}
</style>
