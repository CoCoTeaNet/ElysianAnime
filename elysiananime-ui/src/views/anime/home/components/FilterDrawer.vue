<template>
  <el-drawer :model-value="modelValue" title="筛选" size="320px" @update:model-value="$emit('update:modelValue', $event)">
    <el-form label-position="top">
      <el-form-item label="追番进度">
        <el-checkbox-group v-model="form.status" :disabled="statusLocked">
          <el-checkbox label="0">未看</el-checkbox>
          <el-checkbox label="1">已看完</el-checkbox>
          <el-checkbox label="2">在看</el-checkbox>
        </el-checkbox-group>
        <p v-if="statusLocked" class="ea-fd__hint">当前页签已限定追番进度，切换回「全部番剧」或「我的追番」才能按进度筛选</p>
      </el-form-item>
      <el-form-item label="季度">
        <el-checkbox-group v-model="form.months">
          <el-checkbox v-for="m in months" :key="m" :label="m">{{ m }}</el-checkbox>
        </el-checkbox-group>
      </el-form-item>
      <el-form-item label="年份">
        <el-select v-model="form.years" multiple collapse-tags placeholder="全部" clearable style="width: 100%">
          <el-option v-for="y in years" :key="y" :label="y" :value="y"/>
        </el-select>
      </el-form-item>
      <el-form-item label="资源库">
        <el-switch v-model="form.hasResource" :active-value="1" :inactive-value="-1" active-text="只看有资源"/>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="onReset">重置</el-button>
      <el-button type="primary" @click="onApply">应用</el-button>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
import {reactive, watch} from "vue";

export interface HomeFilters {
  status: string[];
  months: string[];
  years: string[];
  hasResource: number;
}

const props = defineProps<{ modelValue: boolean; filters: HomeFilters; statusLocked?: boolean }>();
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void;
  (e: 'apply', filters: HomeFilters): void;
}>();

const months = ['1月', '4月', '7月', '10月'];
const years: string[] = [];
for (let i = 0, c = new Date().getFullYear(); i < c - 2010; i++) {
  years.push('' + (c - i));
}
years.push('2010往前');

const form = reactive<HomeFilters>({status: [], months: [], years: [], hasResource: 1});

watch(() => props.modelValue, (open) => {
  if (open) {
    Object.assign(form, JSON.parse(JSON.stringify(props.filters)));
  }
});

const onReset = () => {
  form.status = [];
  form.months = [];
  form.years = [];
  // 重置回默认状态：只看有资源默认开启
  form.hasResource = 1;
  emit('apply', {...form});
};

const onApply = () => {
  // 页签已限定进度时进度勾选不生效，这里再兜一层，避免它残留到「全部番剧」
  emit('apply', {...form, status: props.statusLocked ? [] : [...form.status]});
  emit('update:modelValue', false);
};
</script>

<style scoped>
.ea-fd__hint {
  margin: var(--ea-space-1) 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ea-text-3);
}
</style>
