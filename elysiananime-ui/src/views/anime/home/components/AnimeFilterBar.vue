<template>
  <div class="ea-fbar">
    <el-input
        v-model="searchKey"
        class="ea-fbar__search"
        placeholder="搜索番剧"
        clearable
        :prefix-icon="Search"
        @keyup.enter="onSearch"
        @clear="onSearch"
    />
    <el-button :icon="Filter" :class="{'is-filtered': activeCount > 0}" @click="$emit('open-filter')">
      筛选
      <span v-if="activeCount > 0" class="ea-fbar__badge">{{ activeCount }}</span>
    </el-button>
    <el-button plain type="primary" :icon="Promotion" @click="$emit('quick-subscribe')">快速订阅</el-button>
    <el-button type="primary" :icon="Plus" @click="$emit('add')">添加番剧</el-button>
  </div>
</template>

<script setup lang="ts">
import {ref, watch} from "vue";
import {Filter, Plus, Promotion, Search} from "@element-plus/icons-vue";

const props = defineProps<{ keyword: string; activeCount?: number }>();
const emit = defineEmits<{
  (e: 'search', keyword: string): void;
  (e: 'open-filter'): void;
  (e: 'quick-subscribe'): void;
  (e: 'add'): void;
}>();

const searchKey = ref(props.keyword);

// 关键字可能来自地址栏（刷新、前进后退、从详情页返回），必须回填到输入框，
// 否则搜索框显示为空，用户会以为筛选没生效
watch(() => props.keyword, (kw) => {
  if (kw !== searchKey.value) {
    searchKey.value = kw;
  }
});

const onSearch = () => emit('search', searchKey.value.trim());
</script>

<style scoped>
.ea-fbar {
  display: flex;
  align-items: center;
  gap: var(--ea-space-2);
  flex-wrap: wrap;
}

.ea-fbar__search {
  width: 220px;
}

/* 有筛选条件时按钮描边高亮，避免用户忘记自己筛过什么 */
:deep(.el-button.is-filtered) {
  color: var(--ea-color-primary);
  border-color: var(--ea-color-primary);
  background: var(--el-color-primary-light-9);
}

.ea-fbar__badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 16px;
  height: 16px;
  margin-left: 4px;
  padding: 0 4px;
  border-radius: 8px;
  font-size: 11px;
  line-height: 1;
  color: #fff;
  background: var(--ea-color-primary);
}

@media (max-width: 768px) {
  .ea-fbar__search {
    width: 140px;
  }
}
</style>
