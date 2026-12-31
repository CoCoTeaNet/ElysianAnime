<template>
  <el-dialog
      :model-value="visible"
      :show-close="false"
      :close-on-click-modal="false"
      :close-on-press-escape="false"
      width="min(1120px, 92vw, calc((100dvh - 170px) * 16 / 9))"
      align-center
      class="playback-dialog"
      append-to-body
      @update:model-value="onVisibleChange"
  >
    <div class="playback-dialog__wrap" @mousemove="showChrome" @mouseleave="scheduleHideChrome">
      <!-- 顶部栏：随控制条显隐 -->
      <div class="playback-dialog__header" :class="{'is-hidden': chromeHidden}">
        <span class="playback-dialog__title">{{ opusName }} {{ currentTitle }}</span>
        <div class="playback-dialog__actions">
          <!-- 内封字幕：服务端抽成 WebVTT 后由浏览器原生字幕层渲染 -->
          <el-dropdown
              v-if="subtitleList.length"
              trigger="click"
              placement="bottom-end"
              @command="onSelectSubtitle"
          >
            <button
                class="playback-dialog__mode playback-dialog__sub-btn"
                :class="{'is-active': activeSubtitle !== null}"
                title="内封字幕（服务端抽成 WebVTT）"
            >
              {{ activeSubtitleLabel || '字幕' }}
              <el-icon :size="12"><ArrowDown/></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="off">
                  {{ activeSubtitle === null ? '✓ ' : '' }}关闭字幕
                </el-dropdown-item>
                <el-dropdown-item
                    v-for="(track, trackIndex) in subtitleList"
                    :key="track.index"
                    :command="String(track.index)"
                    :divided="trackIndex === 0"
                >
                  {{ (activeSubtitle === track.index ? '✓ ' : '') + track.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <!-- 两种链路：直连原文件 / 服务端转成 MP4 -->
          <div class="playback-dialog__modes" role="group" aria-label="播放链路">
            <button
                class="playback-dialog__mode"
                :class="{'is-active': mode === 'direct'}"
                title="直连：原文件直接播放，秒开、不占用服务器 CPU"
                @click="switchMode('direct')">直连</button>
            <button
                class="playback-dialog__mode"
                :class="{'is-active': mode === 'compat'}"
                title="兼容：服务端转成 MP4，可播放 MKV / HEVC 等浏览器不支持的片源"
                @click="switchMode('compat')">兼容</button>
          </div>
          <el-icon class="playback-dialog__close" :size="20" @click="requestClose">
            <Close/>
          </el-icon>
        </div>
      </div>

      <!-- 播放器 / 错误态 -->
      <div class="playback-dialog__stage">
        <video-stage
            v-if="!error"
            ref="stageRef"
            @metadata="onMetadata"
            @ended="onEnded"
            @error="onStreamError"
            @pause="onPause"
            @play="chromeVisible = true"
            @seeked="onSeeked"
            @timeupdate="onTimeUpdate"
        />
        <player-error-state
            v-else
            :error="error"
            :can-rescan="canRescan"
            @retry="loadCurrent"
            @rescan="$emit('rescan')"
        />
        <!-- 直连失败时给一个一步切换的出口，不用自己去找右上角 -->
        <div v-if="error && mode === 'direct'" class="playback-dialog__fallback">
          <el-button size="small" type="primary" plain @click="switchMode('compat')">
            改用兼容模式重试
          </el-button>
        </div>
        <!-- 兼容版本准备中：转封装通常几秒，转码会久一些 -->
        <div v-if="preparing" class="playback-dialog__prepare">
          <p class="playback-dialog__prepare-title">正在准备兼容版本</p>
          <el-progress :percentage="prepareProgress" :stroke-width="6" :show-text="false"/>
          <p class="playback-dialog__prepare-hint">{{ prepareMessage }} · {{ prepareProgress }}%</p>
          <p class="playback-dialog__prepare-tip">首次播放需要把片源转成 MP4，完成后再次打开秒开</p>
        </div>
        <!-- 自动下一集倒计时 -->
        <div v-if="countdown > 0" class="playback-dialog__next">
          <span>{{ countdown }} 秒后播放下一集</span>
          <el-button size="small" type="primary" @click="goNext">立即播放</el-button>
          <el-button size="small" @click="cancelCountdown">取消</el-button>
        </div>
        <!-- 最后一集快播完：提示可手动标记「已看完」 -->
        <div v-if="showFinishPrompt" class="playback-dialog__finish">
          <span class="playback-dialog__finish-text">最后一集快看完，要标记为「已看完」吗？</span>
          <el-button
              size="small"
              type="primary"
              :loading="markingFinished"
              @click="markFinishedFromPrompt"
          >标记已看完</el-button>
          <el-button size="small" text class="playback-dialog__finish-later" @click="dismissFinishPrompt">暂不</el-button>
        </div>
      </div>

      <!-- 选集条 -->
      <div class="playback-dialog__strip" :class="{'is-hidden': chromeHidden}">
        <episode-strip
            :media-list="mediaList"
            :current-media-id="currentMediaId"
            :progress-map="progressMap"
            :latest-episode-key="latestEpisodeKey"
            @select="onSelectEpisode"
        />
      </div>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import {computed, onBeforeUnmount, ref, watch} from "vue";
import {ArrowDown, Close} from "@element-plus/icons-vue";
import {ElMessage} from "element-plus";
import {router} from "@/router";
import {API_BASE} from "@/utils/axios-util";
import VideoStage from "@/components/player/VideoStage.vue";
import EpisodeStrip from "@/components/player/EpisodeStrip.vue";
import PlayerErrorState from "@/components/player/PlayerErrorState.vue";
import {
  createProgressReporter,
  formatDuration,
  PlaybackState,
  shouldRestartFromStart
} from "@/composables/usePlaybackProgress";
import {prepareTranscode, subtitleTracks, transcodeStatus, type SubtitleTrack, type TranscodeStatus} from "@/api/anime/ani-media-api";
import userOpusApi from "@/api/anime/ani-user-opus-api";
import {ApiResultEnum} from "@/api/ApiResultEnum";

const props = defineProps<{
  visible: boolean;
  opusId: string;
  opusName: string;
  mediaList: any[];
  currentMediaId: string;
  progressMap: Record<string, { positionMs: number; durationMs: number; isCompleted: number }>;
  latestEpisodeKey: string;
  /** 作品观看状态：1 表示已手动标记已看完 */
  readStatus?: number;
  /** 初始续播位置（秒），来自 ?t= 或该集已有进度 */
  resumeSec: number;
  canRescan: boolean;
}>();

const emit = defineEmits<{
  (e: 'update:visible', value: boolean): void;
  (e: 'switch', media: any): void;
  (e: 'rescan'): void;
  (e: 'progress', result: any): void;
  (e: 'marked-finished'): void;
}>();

const stageRef = ref<InstanceType<typeof VideoStage>>();
const error = ref<string>('');
const chromeVisible = ref<boolean>(true);
const countdown = ref<number>(0);

/**
 * 播放链路：direct 直连原文件，compat 走服务端转封装 / 转码
 * 偏好写 localStorage，下次打开沿用
 */
type PlaybackMode = 'direct' | 'compat';
const MODE_STORAGE_KEY = 'ea.playback.mode';
const mode = ref<PlaybackMode>(readMode());
const preparing = ref<boolean>(false);
const prepareProgress = ref<number>(0);
const prepareMessage = ref<string>('');
/** 兼容准备的轮询序号：切集 / 切链路时自增，旧轮询自动作废 */
let prepareSeq = 0;
let prepareTimer: number | null = null;

function readMode(): PlaybackMode {
  try {
    return localStorage.getItem(MODE_STORAGE_KEY) === 'compat' ? 'compat' : 'direct';
  } catch (e) {
    // 隐私模式下 localStorage 可能不可用
    return 'direct';
  }
}

const reporter = createProgressReporter();
let hideChromeTimer: number | null = null;
let countdownTimer: number | null = null;
let pendingResumeSec = 0;
let pagehideInstalled = false;
let switching = false;
let loadToken = 0;
/** el-dialog 关闭时还会额外触发一次 update:model-value，防止 close 被上报两次 */
let closing = false;

const currentMedia = computed(() =>
    props.mediaList.find(item => item.mediaId === props.currentMediaId));

const currentTitle = computed(() => {
  const media = currentMedia.value;
  if (!media) {
    return '';
  }
  return media.displayName || media.episodeKey;
});

/** 最后一集播放到该比例视为「快看完了」，与服务端判定单集看完的 95% 对齐 */
const FINISH_PROMPT_RATIO = 0.95;
const nearEndPromptVisible = ref<boolean>(false);
/** 用户点过「暂不」后本集不再提示，切集或重新打开弹窗时重置 */
const finishPromptDismissed = ref<boolean>(false);
const markingFinished = ref<boolean>(false);

const isLastEpisode = computed(() => {
  const media = currentMedia.value;
  if (!media) {
    return false;
  }
  if (props.latestEpisodeKey) {
    return media.episodeKey === props.latestEpisodeKey;
  }
  const list = props.mediaList;
  return list.length > 0 && list[list.length - 1]?.mediaId === media.mediaId;
});

const hasMarkedFinished = computed(() => Number(props.readStatus) === 1);

/** 只在最后一集、未标记已看完、未点过暂不且有播放器时展示 */
const showFinishPrompt = computed(() =>
    nearEndPromptVisible.value
    && isLastEpisode.value
    && !hasMarkedFinished.value
    && !finishPromptDismissed.value
    && !error.value);

const resetFinishPrompt = () => {
  nearEndPromptVisible.value = false;
  finishPromptDismissed.value = false;
  markingFinished.value = false;
};

const onTimeUpdate = (currentTime: number, duration: number) => {
  if (!isLastEpisode.value || hasMarkedFinished.value || finishPromptDismissed.value) {
    return;
  }
  if (duration <= 0) {
    return;
  }
  const ratio = currentTime / duration;
  if (ratio >= FINISH_PROMPT_RATIO) {
    nearEndPromptVisible.value = true;
  } else if (ratio < 0.5) {
    // 被拖回片头时收起提示，再次接近片尾还会弹
    nearEndPromptVisible.value = false;
  }
};

const dismissFinishPrompt = () => {
  nearEndPromptVisible.value = false;
  finishPromptDismissed.value = true;
};

const markFinishedFromPrompt = async () => {
  if (markingFinished.value) {
    return;
  }
  markingFinished.value = true;
  try {
    const res: any = await userOpusApi.update({opusId: props.opusId, readStatus: 1});
    if (res?.code === ApiResultEnum.SUCCESS) {
      nearEndPromptVisible.value = false;
      ElMessage.success('已标记为看完');
      emit('marked-finished');
    } else {
      ElMessage.error(res?.message || '标记失败，请稍后重试');
    }
  } catch (e) {
    ElMessage.error('标记失败，请稍后重试');
  } finally {
    markingFinished.value = false;
  }
};

const streamUrl = (mediaId: string) => `${API_BASE}/anime/media/${mediaId}/stream`;
/** 兼容链路：服务端转封装 / 转码后的 MP4，支持 Range 与拖动 */
const compatUrl = (mediaId: string) => `${API_BASE}/anime/media/${mediaId}/transcode/stream`;
/** 内封字幕抽出来的 WebVTT，给 <track> 直接请求（鉴权走 cookie） */
const subtitleUrl = (mediaId: string, index: number) => `${API_BASE}/anime/media/${mediaId}/subtitle/${index}`;

/**
 * 字幕偏好存语言而不是轨序号：不同集 / 不同片源的字幕轨序号会变，语言才稳定。
 * 'off' 表示用户明确关掉，空字符串表示从没选过（默认不挂字幕）。
 */
const SUBTITLE_STORAGE_KEY = 'ea.playback.subtitle';
const subtitleList = ref<SubtitleTrack[]>([]);
const activeSubtitle = ref<number | null>(null);
/** 字幕请求序号：切集时自增，旧响应直接丢弃，避免串到下一集的轨上 */
let subtitleSeq = 0;

const readSubtitlePref = (): string => {
  try {
    return localStorage.getItem(SUBTITLE_STORAGE_KEY) || '';
  } catch (e) {
    return '';
  }
};

const writeSubtitlePref = (value: string) => {
  try {
    localStorage.setItem(SUBTITLE_STORAGE_KEY, value);
  } catch (e) {
    // 存不下只影响下次默认，不影响本次播放
  }
};

const activeSubtitleLabel = computed(() => {
  const found = subtitleList.value.find(item => item.index === activeSubtitle.value);
  return found ? found.label : '';
});

/** 把当前列表与选中轨同步给播放器；播放器还没建好时由它自己存着，建好后挂载 */
const applySubtitles = () => {
  const mediaId = props.currentMediaId;
  const sources = subtitleList.value.map(item => ({
    index: item.index,
    label: item.label,
    lang: item.language || '',
    src: subtitleUrl(mediaId, item.index)
  }));
  stageRef.value?.setSubtitles(sources, activeSubtitle.value);
};

const resetSubtitles = () => {
  subtitleSeq += 1;
  subtitleList.value = [];
  activeSubtitle.value = null;
  stageRef.value?.setSubtitles([], null);
};

/**
 * 拉取当前集的字幕轨；没有内封字幕就保持空列表，界面上不出现入口
 */
const loadSubtitles = async (mediaId: string) => {
  const seq = ++subtitleSeq;
  try {
    const res: any = await subtitleTracks(mediaId);
    if (seq !== subtitleSeq || mediaId !== props.currentMediaId) {
      return;
    }
    const list: SubtitleTrack[] = res?.code === 200 ? (res.data || []) : [];
    subtitleList.value = list;
    const pref = readSubtitlePref();
    const matched = pref && pref !== 'off'
        ? list.find(item => item.language === pref || item.label === pref)
        : undefined;
    activeSubtitle.value = matched ? matched.index : null;
    applySubtitles();
  } catch (e) {
    if (seq !== subtitleSeq) {
      return;
    }
    subtitleList.value = [];
    activeSubtitle.value = null;
  }
};

const onSelectSubtitle = (command: string | number) => {
  if (command === 'off') {
    activeSubtitle.value = null;
    writeSubtitlePref('off');
  } else {
    const index = Number(command);
    const track = subtitleList.value.find(item => item.index === index);
    if (!track) {
      return;
    }
    activeSubtitle.value = index;
    writeSubtitlePref(track.language || track.label);
  }
  applySubtitles();
};

const getState = (): PlaybackState => {
  const state = stageRef.value?.getState();
  return {
    opusId: props.opusId,
    mediaId: props.currentMediaId,
    episodeKey: currentMedia.value?.episodeKey || '',
    currentTime: state?.currentTime || 0,
    duration: state?.duration || 0,
    paused: state ? state.paused : true
  };
};

const onVisibleChange = (value: boolean) => {
  if (!value) {
    requestClose();
  }
  emit('update:visible', value);
};

const showChrome = () => {
  chromeVisible.value = true;
  scheduleHideChrome();
};

const scheduleHideChrome = () => {
  if (hideChromeTimer !== null) {
    window.clearTimeout(hideChromeTimer);
  }
  hideChromeTimer = window.setTimeout(() => {
    chromeVisible.value = false;
  }, 3000);
};

const resumeSecFor = (mediaId: string): number => {
  const media = props.mediaList.find(item => item.mediaId === mediaId);
  const progress = media ? props.progressMap[media.episodeKey] : null;
  if (!progress || progress.isCompleted === 1) {
    return 0;
  }
  return Math.floor((progress.positionMs || 0) / 1000);
};

/** 弹窗首次渲染 + HEAD 探测期间 stage 可能还没挂载，等它出现而不是丢弃 open */
const waitForStage = async (): Promise<InstanceType<typeof VideoStage> | undefined> => {
  if (stageRef.value) {
    return stageRef.value;
  }
  await new Promise<void>(resolve => {
    const stop = watch(stageRef, value => {
      if (value) {
        stop();
        resolve();
      }
    }, {flush: 'post'});
    window.setTimeout(() => {
      stop();
      resolve();
    }, 3000);
  });
  return stageRef.value;
};

const loadStream = async () => {
  const mediaId = props.currentMediaId;
  if (!mediaId) {
    return;
  }
  const token = ++loadToken;
  error.value = '';
  // 流接口自己写状态码，先探一次才能区分登录失效与编码问题
  try {
    const resp = await fetch(streamUrl(mediaId), {method: 'HEAD'});
    if (token !== loadToken) {
      return;
    }
    if (resp.status === 401) {
      error.value = '登录已失效，请重新登录';
      return;
    }
    if (resp.status === 404) {
      error.value = '文件不存在，可能已被移动或删除';
      return;
    }
  } catch (e) {
    if (token !== loadToken) {
      return;
    }
    error.value = '无法连接服务器';
    return;
  }
  const stage = await waitForStage();
  if (token !== loadToken) {
    return;
  }
  stage?.open(streamUrl(mediaId));
};

/** 停掉兼容准备轮询；序号自增让在途请求的回调直接退出 */
const stopPrepare = () => {
  prepareSeq += 1;
  if (prepareTimer !== null) {
    window.clearTimeout(prepareTimer);
    prepareTimer = null;
  }
  preparing.value = false;
};

const applyPrepareStatus = (status: TranscodeStatus) => {
  prepareProgress.value = Math.max(0, Math.min(100, status.progress || 0));
  prepareMessage.value = status.videoCopy
      ? '正在转封装（不重新编码，画质无损）'
      : '正在转码（HEVC / AV1 等浏览器不支持的编码）';
};

/**
 * 兼容链路：先让服务端准备 MP4，转好再交给播放器
 * 转封装通常几秒，转码可能几分钟，期间显示进度并可切回直连
 */
const loadCompat = async (mediaId: string) => {
  const seq = ++prepareSeq;
  preparing.value = true;
  prepareProgress.value = 0;
  prepareMessage.value = '正在读取片源信息';
  error.value = '';

  const alive = () => seq === prepareSeq && mediaId === props.currentMediaId;

  let res: any;
  try {
    res = await prepareTranscode(mediaId);
  } catch (e: any) {
    if (!alive()) {
      return;
    }
    preparing.value = false;
    error.value = e?.response?.data?.message || '兼容版本准备失败，请稍后重试';
    return;
  }
  if (!alive()) {
    return;
  }
  if (res?.code !== 200) {
    preparing.value = false;
    error.value = res?.message || '兼容版本准备失败';
    return;
  }
  const first: TranscodeStatus = res.data;
  if (first.state === 'READY') {
    preparing.value = false;
    openCompat(mediaId);
    return;
  }
  if (first.state === 'FAILED') {
    preparing.value = false;
    error.value = first.message || '兼容版本准备失败';
    return;
  }
  applyPrepareStatus(first);

  const poll = async () => {
    if (!alive()) {
      return;
    }
    try {
      const resp: any = await transcodeStatus(mediaId);
      if (!alive()) {
        return;
      }
      if (resp?.code === 200) {
        const status: TranscodeStatus = resp.data;
        if (status.state === 'READY') {
          preparing.value = false;
          openCompat(mediaId);
          return;
        }
        if (status.state === 'FAILED') {
          preparing.value = false;
          error.value = status.message || '兼容版本准备失败';
          return;
        }
        applyPrepareStatus(status);
      }
    } catch (e) {
      // 单次轮询失败不打断，下一轮继续
    }
    prepareTimer = window.setTimeout(poll, 1000);
  };
  prepareTimer = window.setTimeout(poll, 800);
};

const openCompat = async (mediaId: string) => {
  const stage = await waitForStage();
  if (mediaId !== props.currentMediaId) {
    return;
  }
  stage?.open(compatUrl(mediaId));
};

/** 按当前链路加载当前集；切集、切链路、重试都走这里 */
const loadCurrent = () => {
  stopPrepare();
  error.value = '';
  // 换源前先清掉上一集的字幕，避免新集画面挂旧集字幕
  resetSubtitles();
  // 先关掉旧源，避免切换期间两个流同时占带宽
  stageRef.value?.close();
  if (mode.value === 'compat') {
    loadCompat(props.currentMediaId);
  } else {
    loadStream();
  }
  // 字幕与视频并行拉取，互不阻塞；拿不到就只是没有字幕入口
  loadSubtitles(props.currentMediaId);
};

/** 切换链路：记住当前位置，切完从原处继续 */
const switchMode = (next: PlaybackMode) => {
  if (next === mode.value) {
    return;
  }
  const position = getState().currentTime || 0;
  mode.value = next;
  try {
    localStorage.setItem(MODE_STORAGE_KEY, next);
  } catch (e) {
    // 存不下只影响下次默认值，不影响本次播放
  }
  pendingResumeSec = position > 0.5 ? Math.floor(position) : 0;
  loadCurrent();
};

const onMetadata = () => {
  const state = getState();
  // 恢复进度必须等 metadata 就绪（不能固定延时），≥0.95 视为看完从头播
  if (pendingResumeSec > 0 && state.duration > 0) {
    if (shouldRestartFromStart(pendingResumeSec, state.duration)) {
      stageRef.value?.seek(0);
    } else {
      stageRef.value?.seek(pendingResumeSec);
      ElMessage({
        message: `已从 ${formatDuration(pendingResumeSec)} 继续播放`,
        type: 'primary',
        duration: 5000
      });
    }
    pendingResumeSec = 0;
  }
  reporter.startTimer(getState);
};

const onPause = () => {
  reporter.report('pause', getState());
};

const onSeeked = () => {
  reporter.report('seek', getState());
};

const onStreamError = () => {
  if (error.value) {
    return;
  }
  error.value = mode.value === 'compat'
      ? '兼容版本加载失败，请重试或切回直连'
      : '视频加载失败，可能是编码不支持（如 HEVC / AV1），可改用兼容模式';
};

const onEnded = async () => {
  reporter.stopTimer();
  const result = await reporter.report('ended', getState());
  const nextMediaId = result?.nextMediaId && result.nextMediaId !== '0' ? result.nextMediaId : '';
  if (!nextMediaId) {
    // 播放结束不等于整部作品「已看完」——作品级状态只由手动标记决定
    if (isLastEpisode.value && !hasMarkedFinished.value && !finishPromptDismissed.value) {
      nearEndPromptVisible.value = true;
    } else {
      ElMessage({message: '本集已看完', type: 'success'});
    }
    return;
  }
  countdown.value = 3;
  countdownTimer = window.setInterval(() => {
    countdown.value -= 1;
    if (countdown.value <= 0) {
      goNext();
    }
  }, 1000);
};

const goNext = () => {
  cancelCountdown();
  // ended 结果里的下一集
  const result = lastResult.value;
  const nextMediaId = result?.nextMediaId && result.nextMediaId !== '0' ? result.nextMediaId : '';
  const next = props.mediaList.find(item => item.mediaId === nextMediaId);
  if (next) {
    switchTo(next);
  }
};

const lastResult = ref<any>(null);
reporter.setResultHandler(result => {
  lastResult.value = result;
  emit('progress', result);
});

const cancelCountdown = () => {
  if (countdownTimer !== null) {
    window.clearInterval(countdownTimer);
    countdownTimer = null;
  }
  countdown.value = 0;
};

const onSelectEpisode = (media: any) => {
  if (media.mediaId === props.currentMediaId) {
    return;
  }
  switchTo(media);
};

const switchTo = async (media: any) => {
  cancelCountdown();
  if (!switching) {
    switching = true;
    try {
      // 切集前先 flush 当前集进度
      await reporter.report('close', getState());
    } finally {
      switching = false;
    }
  }
  reporter.stopTimer();
  reporter.reset();
  // 换集由 currentMediaId watcher 统一加载，并按目标集历史进度续播
  emit('switch', media);
  router.replace({query: {...router.currentRoute.value.query, ep: media.mediaId}});
};

const requestClose = () => {
  if (closing) {
    return;
  }
  closing = true;
  cancelCountdown();
  stopPrepare();
  reporter.stopTimer();
  reporter.report('close', getState());
  stageRef.value?.close();
  emit('update:visible', false);
};

const onPageHide = () => {
  reporter.beacon(getState());
};

/**
 * 打开与换集合并成一个 watcher：同一 tick 内 visible + currentMediaId 一起变化时只触发一次，
 * 避免第二个 watcher 把刚设置的 pendingResumeSec 清零、并重复加载。
 */
watch([() => props.visible, () => props.currentMediaId],
    ([visible, mediaId], [oldVisible, oldMediaId]) => {
      if (!visible) {
        if (oldVisible) {
          // 父组件直接关闭（如浏览器后退）时在这里补报，requestClose 已报过则跳过
          if (!closing) {
            reporter.report('close', getState());
          }
          closing = true;
          window.removeEventListener('pagehide', onPageHide);
          pagehideInstalled = false;
          stageRef.value?.close();
        }
        resetFinishPrompt();
        return;
      }
      if (!oldVisible) {
        closing = false;
        resetFinishPrompt();
        // 打开弹窗：续播位置以父组件传入为准（?t= 优先，其次历史进度）
        pendingResumeSec = props.resumeSec;
        if (!pagehideInstalled) {
          window.addEventListener('pagehide', onPageHide);
          pagehideInstalled = true;
        }
        loadCurrent();
        return;
      }
      if (mediaId && mediaId !== oldMediaId) {
        // 弹窗内换集：续播目标集自己的历史进度
        resetFinishPrompt();
        reporter.reset();
        pendingResumeSec = resumeSecFor(mediaId);
        loadCurrent();
      }
    });

// 快捷键：只在弹窗打开且焦点不在输入框时生效
const onKeydown = (e: KeyboardEvent) => {
  if (!props.visible) {
    return;
  }
  const target = e.target as HTMLElement;
  if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA')) {
    return;
  }
  const stage = stageRef.value;
  switch (e.key) {
    case ' ':
    case 'k':
    case 'K':
      e.preventDefault();
      getState().paused ? stage?.play() : stage?.pause();
      break;
    case 'ArrowLeft':
      stage?.seek(Math.max(0, getState().currentTime - 5));
      break;
    case 'ArrowRight':
      stage?.seek(getState().currentTime + 5);
      break;
    case 'ArrowUp':
      e.preventDefault();
      stage?.adjustVolume(0.1);
      break;
    case 'ArrowDown':
      e.preventDefault();
      stage?.adjustVolume(-0.1);
      break;
    case 'm':
    case 'M':
      stage?.mute();
      break;
    case 'f':
    case 'F':
      stage?.getFullscreen();
      break;
    case 'Escape':
      if (document.fullscreenElement) {
        document.exitFullscreen();
      } else {
        requestClose();
      }
      break;
    case '[': {
      const idx = props.mediaList.findIndex(item => item.mediaId === props.currentMediaId);
      if (idx > 0) {
        switchTo(props.mediaList[idx - 1]);
      }
      break;
    }
    case ']': {
      const idx = props.mediaList.findIndex(item => item.mediaId === props.currentMediaId);
      if (idx >= 0 && idx < props.mediaList.length - 1) {
        switchTo(props.mediaList[idx + 1]);
      }
      break;
    }
  }
};

window.addEventListener('keydown', onKeydown);

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown);
  window.removeEventListener('pagehide', onPageHide);
  stopPrepare();
  reporter.stopTimer();
  cancelCountdown();
});
</script>

<style scoped>
.playback-dialog__wrap {
  background: #0B0B0F;
  border-radius: var(--ea-radius-lg);
  overflow: hidden;
}

.playback-dialog__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--ea-space-3) var(--ea-space-4);
  color: #E5E7EB;
  transition: opacity 200ms;
}

.playback-dialog__header.is-hidden,
.playback-dialog__strip.is-hidden {
  opacity: 0;
  pointer-events: none;
}

.playback-dialog__title {
  font-size: 15px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.playback-dialog__actions {
  display: flex;
  align-items: center;
  gap: var(--ea-space-3);
  flex: none;
}

/* 链路切换：两个小按钮，避免 Element 控件在暗色顶栏里显得笨重 */
.playback-dialog__modes {
  display: inline-flex;
  border: 1px solid rgba(255, 255, 255, .18);
  border-radius: 6px;
  overflow: hidden;
}

.playback-dialog__mode {
  padding: 3px 10px;
  border: 0;
  background: transparent;
  color: #9CA3AF;
  font-size: 12px;
  line-height: 18px;
  cursor: pointer;
  transition: background 150ms, color 150ms;
}

.playback-dialog__mode:hover {
  color: #E5E7EB;
}

.playback-dialog__mode.is-active {
  background: rgba(255, 255, 255, .16);
  color: #F9FAFB;
}

/* 字幕下拉的触发器：和链路按钮同一套观感，多一条边框便于识别 */
.playback-dialog__sub-btn {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  max-width: 132px;
  border: 1px solid rgba(255, 255, 255, .18);
  border-radius: 6px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.playback-dialog__sub-btn:hover {
  border-color: rgba(255, 255, 255, .32);
}

.playback-dialog__close {
  cursor: pointer;
  color: #E5E7EB;
}

/* 直连失败时的一步切换按钮 */
.playback-dialog__fallback {
  position: absolute;
  left: 50%;
  bottom: 56px;
  transform: translateX(-50%);
}

/* 兼容版本准备遮罩：盖住播放器但保留控制条可点关闭 */
.playback-dialog__prepare {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--ea-space-3);
  padding: 0 16%;
  background: rgba(11, 11, 15, .9);
  color: #E5E7EB;
  text-align: center;
}

.playback-dialog__prepare-title {
  margin: 0;
  font-size: 15px;
}

.playback-dialog__prepare-hint {
  margin: 0;
  font-size: 12px;
  color: #9CA3AF;
}

.playback-dialog__prepare-tip {
  margin: 0;
  font-size: 12px;
  color: #6B7280;
}

.playback-dialog__prepare :deep(.el-progress) {
  width: 260px;
  max-width: 100%;
}

.playback-dialog__prepare :deep(.el-progress-bar__outer) {
  background: rgba(255, 255, 255, .12);
}

.playback-dialog__stage {
  position: relative;
  aspect-ratio: 16 / 9;
}

.playback-dialog__next {
  position: absolute;
  left: 50%;
  bottom: 64px;
  transform: translateX(-50%);
  display: flex;
  align-items: center;
  gap: var(--ea-space-3);
  padding: var(--ea-space-2) var(--ea-space-4);
  background: rgba(12, 12, 16, .8);
  border-radius: var(--ea-radius-sm);
  color: #E5E7EB;
  font-size: 13px;
}

/* 最后一集快播完时的标记提示：浮在控制条上方，按钮可直接操作 */
.playback-dialog__finish {
  position: absolute;
  left: 50%;
  bottom: 64px;
  transform: translateX(-50%);
  z-index: 3;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: var(--ea-space-2) var(--ea-space-3);
  max-width: calc(100% - 32px);
  padding: var(--ea-space-2) var(--ea-space-4);
  background: rgba(12, 12, 16, .88);
  border: 1px solid rgba(255, 255, 255, .12);
  border-radius: var(--ea-radius-sm);
  color: #E5E7EB;
  font-size: 13px;
  box-shadow: 0 6px 20px rgba(0, 0, 0, .35);
}

.playback-dialog__finish-text {
  min-width: 0;
}

.playback-dialog__finish-later {
  color: #9CA3AF;
}

.playback-dialog__finish-later:hover {
  color: #E5E7EB;
}

.playback-dialog__strip {
  padding: var(--ea-space-3) var(--ea-space-4);
  transition: opacity 200ms;
}
</style>

<style>
.playback-dialog .el-dialog__header {
  display: none;
}

.playback-dialog .el-dialog__body {
  padding: 0;
  background: #0B0B0F;
}
</style>
