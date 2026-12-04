<template>
  <el-dialog
      v-model="visible"
      title="系统工具"
      width="min(680px, 92vw)"
      align-center
      append-to-body
      class="sys-tools"
  >
    <!-- 版本信息：确认线上跑的是哪一次构建 -->
    <section class="sys-tools__section">
      <h4 class="sys-tools__title">版本信息</h4>
      <el-descriptions :column="2" size="small" border>
        <el-descriptions-item label="版本">{{ buildInfo.version }}</el-descriptions-item>
        <el-descriptions-item label="提交">{{ buildInfo.commit }}</el-descriptions-item>
        <el-descriptions-item label="构建时间" :span="2">{{ buildInfo.time }}</el-descriptions-item>
      </el-descriptions>
      <p class="sys-tools__hint">
        这是前端编译时写死的签名。如果和刚发布的版本对不上，说明静态资源没更新或被浏览器缓存。
      </p>
    </section>

    <el-divider/>

    <!-- ffmpeg：内封字幕与兼容播放的共同依赖 -->
    <section class="sys-tools__section">
      <h4 class="sys-tools__title">
        FFmpeg
        <el-tag size="small" type="info" effect="plain">内封字幕 / 兼容播放依赖</el-tag>
      </h4>

      <el-alert
          v-if="status && !status.enabled"
          type="info"
          :closable="false"
          title="字幕抽取功能已在配置中关闭"
          description="elysiananime.ffmpeg.enabled=false 时不下载也不会调用 ffmpeg，字幕与兼容播放都不可用。"
      />

      <template v-else>
        <el-descriptions :column="2" size="small" border>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="stateType" effect="light">{{ stateText }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="版本">{{ status?.version || '—' }}</el-descriptions-item>
          <el-descriptions-item label="平台">{{ status?.platform || '—' }}</el-descriptions-item>
          <el-descriptions-item label="路径">
            <span class="sys-tools__path">{{ status?.path || '—' }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <!-- 下载进度 -->
        <div v-if="isRunning" class="sys-tools__progress">
          <el-progress
              :percentage="percent"
              :stroke-width="8"
              :show-text="false"
              :indeterminate="!hasTotal"
              striped
              striped-flow
          />
          <span class="sys-tools__progress-text">{{ progressText }}</span>
        </div>

        <!-- 未就绪时提供安装入口 -->
        <div v-if="!isReady" class="sys-tools__install">
          <el-input
              v-model="url"
              :disabled="isRunning"
              placeholder="zip 下载地址，留空使用服务端配置的默认源"
              clearable
          >
            <template #append>
              <el-button :disabled="isRunning || !recommendedUrl" @click="useRecommended">推荐地址</el-button>
            </template>
          </el-input>
          <el-button type="primary" :loading="starting" :disabled="isRunning" @click="startInstall">
            {{ isRunning ? '正在安装…' : '下载并安装' }}
          </el-button>
        </div>

        <el-alert
            v-if="failure"
            class="sys-tools__alert"
            type="error"
            :closable="false"
            :title="failure"
        />
        <el-alert
            v-else-if="errorMsg"
            class="sys-tools__alert"
            type="error"
            :closable="false"
            :title="errorMsg"
        />

        <p class="sys-tools__hint">
          静态构建约 100~200MB，装到上面的路径后立即生效，无需重启。
          国内直连 GitHub 较慢时，可在地址前加加速前缀，例如
          <code>https://ghfast.top/https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/…</code>。
          容器部署时该目录在可写层，重建容器会丢失，建议挂载出来或用镜像内置的 ffmpeg。
        </p>
      </template>

      <div class="sys-tools__actions">
        <el-button size="small" :loading="loading" @click="refresh">刷新状态</el-button>
      </div>
    </section>
  </el-dialog>
</template>

<script setup lang="ts">
import {computed, onBeforeUnmount, ref, watch} from "vue";
import {ElMessage} from "element-plus";
import {ffmpegStatus, installFfmpeg, type FfmpegStatus} from "@/api/anime/ani-media-api";
import {buildInfo} from "@/utils/build-info";

const props = defineProps<{ modelValue: boolean }>();
const emit = defineEmits<{(e: 'update:modelValue', value: boolean): void}>();

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value)
});

/** BtbN 静态构建的资产名，与后端 FfmpegInstaller.assetName 保持一致 */
const ASSETS: Record<string, string> = {
  'windows-x64': 'ffmpeg-master-latest-win64-gpl.zip',
  'windows-arm64': 'ffmpeg-master-latest-winarm64-gpl.zip',
  'linux-x64': 'ffmpeg-master-latest-linux64-gpl.zip',
  'linux-arm64': 'ffmpeg-master-latest-linuxarm64-gpl.zip'
};
const DEFAULT_BASE = 'https://github.com/BtbN/FFmpeg-Builds/releases/download/latest';

const status = ref<FfmpegStatus | null>(null);
const loading = ref(false);
const starting = ref(false);
const url = ref('');
const errorMsg = ref('');

const isRunning = computed(() => !!status.value?.running);
const isReady = computed(() => !!status.value?.ready);
const hasTotal = computed(() => (status.value?.totalBytes || 0) > 0);

const percent = computed(() => {
  if (!status.value) return 0;
  if (!hasTotal.value) return 0;
  return Math.min(100, Math.round(status.value.downloadedBytes / status.value.totalBytes * 100));
});

const stateText = computed(() => {
  if (!status.value) return '读取中';
  if (status.value.ready) return '已就绪';
  if (status.value.running) return '下载中';
  if (isFailure(status.value)) return '安装失败';
  return '未安装';
});

const stateType = computed(() => {
  if (!status.value) return 'info';
  if (status.value.ready) return 'success';
  if (status.value.running) return 'primary';
  if (isFailure(status.value)) return 'danger';
  return 'info';
});

/** 失败原因只在非下载中时展示 */
const failure = computed(() => {
  const current = status.value;
  if (!current || current.running || current.ready) return '';
  return isFailure(current) ? current.message : '';
});

const recommendedUrl = computed(() => {
  const asset = ASSETS[status.value?.platform || ''];
  if (asset) {
    return `${DEFAULT_BASE}/${asset}`;
  }
  return status.value?.downloadUrl || '';
});

const progressText = computed(() => {
  const current = status.value;
  if (!current) return '';
  const done = formatBytes(current.downloadedBytes);
  if (current.totalBytes > 0) {
    return `${done} / ${formatBytes(current.totalBytes)}（${percent.value}%）`;
  }
  return `${done} / 大小未知`;
});

function isFailure(current: FfmpegStatus): boolean {
  return !!current.message && current.message.startsWith('下载失败');
}

function formatBytes(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 MB';
  const mb = bytes / 1024 / 1024;
  return mb >= 1024 ? `${(mb / 1024).toFixed(2)} GB` : `${mb.toFixed(1)} MB`;
}

function apply(data: FfmpegStatus) {
  status.value = data;
}

async function refresh() {
  loading.value = true;
  try {
    const res = await ffmpegStatus();
    if (res.code === 200 && res.data) {
      apply(res.data);
    } else {
      errorMsg.value = res.message || '读取 FFmpeg 状态失败';
    }
  } catch (e: any) {
    errorMsg.value = e?.message || '读取 FFmpeg 状态失败';
  } finally {
    loading.value = false;
  }
}

function useRecommended() {
  if (recommendedUrl.value) {
    url.value = recommendedUrl.value;
  }
}

async function startInstall() {
  errorMsg.value = '';
  starting.value = true;
  try {
    const res = await installFfmpeg(url.value.trim() || undefined);
    if (res.code === 200 && res.data) {
      apply(res.data);
      startPolling();
    } else if (res.code === 403) {
      errorMsg.value = '只有管理员可以安装 FFmpeg';
    } else {
      errorMsg.value = res.message || '启动下载失败';
    }
  } catch (e: any) {
    errorMsg.value = e?.message || '启动下载失败';
  } finally {
    starting.value = false;
  }
}

/** 下载是服务端异步任务，用固定间隔轮询状态，就绪或失败后自动停 */
let timer: number | null = null;

function stopPolling() {
  if (timer !== null) {
    window.clearInterval(timer);
    timer = null;
  }
}

function startPolling() {
  stopPolling();
  timer = window.setInterval(async () => {
    const res = await ffmpegStatus();
    if (res.code === 200 && res.data) {
      apply(res.data);
      if (res.data.ready) {
        stopPolling();
        ElMessage.success('FFmpeg 安装完成，字幕功能已可用');
      } else if (!res.data.running) {
        stopPolling();
      }
    }
  }, 1500);
}

async function onOpen() {
  errorMsg.value = '';
  await refresh();
  if (!url.value) {
    useRecommended();
  }
  if (isRunning.value) {
    startPolling();
  }
}

watch(() => props.modelValue, (open: boolean) => {
  if (open) {
    onOpen();
  } else {
    stopPolling();
  }
});

onBeforeUnmount(stopPolling);
</script>

<style scoped>
.sys-tools__section {
  margin-bottom: 4px;
}

.sys-tools__title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 10px;
  font-size: 14px;
  font-weight: 600;
}

.sys-tools__hint {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--el-text-color-secondary);
}

.sys-tools__path {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  word-break: break-all;
}

.sys-tools__progress {
  margin-top: 12px;
}

.sys-tools__progress-text {
  display: inline-block;
  margin-top: 6px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.sys-tools__install {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.sys-tools__alert {
  margin-top: 12px;
}

.sys-tools__actions {
  margin-top: 12px;
}
</style>
