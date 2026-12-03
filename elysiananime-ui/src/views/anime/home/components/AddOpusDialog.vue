<template>
  <el-dialog :model-value="modelValue" title="从 Bangumi 添加番剧" width="480px"
             @update:model-value="$emit('update:modelValue', $event)">
    <el-form>
      <el-form-item label="Bangumi 详细链接">
        <el-input v-model="bgmUrl" placeholder="https://bgm.tv/subject/389772" @keyup.enter="onSubmit(0)"/>
        <el-link type="primary" href="https://bgm.tv" target="_blank">去 Bangumi 查找番剧信息</el-link>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="$emit('update:modelValue', false)">取消</el-button>
      <el-button :loading="loading" type="warning" @click="onSubmit(1)">重刷</el-button>
      <el-button :loading="loading" type="primary" @click="onSubmit(0)">新增</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import {ref, watch} from "vue";
import {ElMessage} from "element-plus";
import {addOpusFromBangumi} from "@/api/anime/ani-opus-api";

const props = defineProps<{ modelValue: boolean }>();
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void;
  (e: 'success'): void;
}>();

const bgmUrl = ref('');
const loading = ref(false);

// 只认 Bangumi 的条目地址，避免把整段搜索结果或别的站点地址丢给后端
const SUBJECT_URL = /^https?:\/\/(?:www\.)?(?:bgm\.tv|bangumi\.tv|chii\.in)\/subject\/\d+/i;

watch(() => props.modelValue, (open) => {
  if (open) {
    bgmUrl.value = '';
  }
});

const normalizeUrl = () => {
  const url = bgmUrl.value.trim();
  if (!url) {
    ElMessage.warning('请先填写 Bangumi 详细链接');
    return null;
  }
  if (!SUBJECT_URL.test(url)) {
    ElMessage.warning('链接格式不正确，应形如 https://bgm.tv/subject/389772');
    return null;
  }
  return url;
};

const onSubmit = async (isCover: number) => {
  const url = normalizeUrl();
  if (!url) {
    return;
  }
  loading.value = true;
  try {
    const data: any = await addOpusFromBangumi({bgmUrl: url, isCover});
    if (data.code === 200) {
      ElMessage.success('提交成功');
      bgmUrl.value = '';
      emit('success');
      emit('update:modelValue', false);
    } else {
      ElMessage.error(data.message || '提交失败');
    }
  } catch {
    ElMessage.error('提交失败，请稍后重试');
  } finally {
    loading.value = false;
  }
};
</script>
