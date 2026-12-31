<template>
  <div class="video-stage">
    <div v-show="ready" ref="stageRef" class="video-stage__player"></div>
    <div v-if="!ready" class="video-stage__loading">
      <span>正在加载…</span>
    </div>
  </div>
</template>

<script setup lang="ts">
import {onBeforeUnmount, ref} from "vue";
import {useXgPlayer} from "@/composables/useXgPlayer";

const emit = defineEmits<{
  (e: 'metadata'): void;
  (e: 'ended'): void;
  (e: 'error'): void;
  (e: 'pause'): void;
  (e: 'play'): void;
  (e: 'seeked'): void;
  (e: 'timeupdate', currentTime: number, duration: number): void;
}>();

const stageRef = ref<HTMLElement>();
const ready = ref<boolean>(false);

const {create, destroy, switchSrc, get} = useXgPlayer();

/**
 * 待挂载的外挂字幕：内封字幕由服务端抽成 WebVTT，<video> 只认 <track>。
 * 存在这里而不是父组件，是因为切源 / 重建播放器时都得重新挂一遍。
 */
interface SubtitleSource {
  index: number;
  label: string;
  lang: string;
  src: string;
}

let subtitleSources: SubtitleSource[] = [];
let activeSubtitleIndex: number | null = null;
/** 已挂到 video 上的 src 组合，用来区分「换集」与「只切语言」 */
let appliedSignature = '';

const videoEl = (): HTMLVideoElement | undefined => (get() as any)?.video;

/**
 * 按当前选中轨校准所有 track 的 mode。
 * <p>
 * 必须在元素进入 textTracks 列表之后再设：track 刚 append 时 mode 还处于 pending，
 * 早设会被浏览器按「默认轨」规则覆盖，出现两条字幕同时 showing。
 */
const syncModes = () => {
  const video = videoEl();
  if (!video) {
    return;
  }
  const elements = Array.from(video.querySelectorAll<HTMLTrackElement>('track[data-ea-sub]'));
  const tracks = video.textTracks;
  for (let i = 0; i < tracks.length; i++) {
    const track = tracks[i];
    const el = elements.find(item => item.track === track);
    const wantShowing = !!el && Number(el.dataset.index) === activeSubtitleIndex;
    track.mode = wantShowing ? 'showing' : 'disabled';
  }
};

/**
 * 把 track 元素挂到 video 上；native 字幕层由浏览器渲染，全屏也跟随
 */
const applySubtitles = () => {
  const video = videoEl();
  if (!video) {
    return;
  }
  const signature = subtitleSources.map(item => item.src).join('|');
  if (signature !== appliedSignature) {
    video.querySelectorAll('track[data-ea-sub]').forEach(el => el.remove());
    subtitleSources.forEach(item => {
      const el = document.createElement('track');
      el.kind = 'subtitles';
      el.label = item.label;
      el.srclang = item.lang || 'und';
      el.src = item.src;
      el.setAttribute('data-ea-sub', '1');
      el.dataset.index = String(item.index);
      // 加载完成后再校准一次：disabled 的轨不会加载，加载过的轨要确保只显示一条
      el.addEventListener('load', syncModes);
      video.appendChild(el);
    });
    appliedSignature = signature;
  }
  syncModes();
  // textTracks 列表是异步更新的，下一轮事件循环再对齐一次最稳
  window.setTimeout(syncModes, 0);
};

const createPlayer = (url: string) => {
  if (!stageRef.value) {
    return;
  }
  // 播放器重建后 video 是新的，之前的 track 元素与签名都失效
  appliedSignature = '';
  create(stageRef.value, {
    onMetadata: () => {
      ready.value = true;
      // 部分浏览器在换源后会把 track 重置，metadata 时再挂一次最稳
      applySubtitles();
      emit('metadata');
    },
    onEnded: () => emit('ended'),
    onError: () => {
      ready.value = false;
      emit('error');
    },
    onPause: () => emit('pause'),
    onPlay: () => emit('play'),
    onSeeked: () => emit('seeked'),
    onTimeUpdate: (currentTime: number, duration: number) => emit('timeupdate', currentTime, duration)
  }, url);
  applySubtitles();
};

onBeforeUnmount(() => {
  destroy();
});

defineExpose({
  /** 实例存在时只切源；close 后重开则重建，避免落空 */
  open: (url: string) => {
    ready.value = false;
    if (get()) {
      switchSrc(url);
      applySubtitles();
    } else {
      createPlayer(url);
    }
  },
  /** 更新字幕轨列表与当前选中的轨（null 为关闭），播放器就绪后自动挂载 */
  setSubtitles: (sources: SubtitleSource[], activeIndex: number | null) => {
    subtitleSources = sources;
    activeSubtitleIndex = activeIndex;
    applySubtitles();
  },
  close: () => {
    destroy();
    appliedSignature = '';
    ready.value = false;
  },
  seek: (sec: number) => get()?.seek(sec),
  play: () => get()?.play(),
  pause: () => get()?.pause(),
  mute: () => {
    const player = get();
    if (player) {
      // xgplayer 的静音属性是 muted，不是 mute
      player.muted = !player.muted;
    }
  },
  /** 音量按步长增减并夹在 0~1，变化会触发 volumechange 由播放器落盘 */
  adjustVolume: (delta: number) => {
    const player = get();
    if (!player) {
      return;
    }
    const next = Math.min(1, Math.max(0, Math.round((player.volume + delta) * 100) / 100));
    player.volume = next;
    // 静音状态下调大音量时顺手取消静音，否则调了也听不见
    if (delta > 0 && next > 0 && player.muted) {
      player.muted = false;
    }
  },
  getFullscreen: () => get()?.getFullscreen(),
  getState: () => {
    const player = get();
    return {
      currentTime: player ? Number(player.currentTime) || 0 : 0,
      duration: player ? Number(player.duration) || 0 : 0,
      paused: player ? player.paused : true
    };
  }
});
</script>

<style scoped>
.video-stage {
  position: relative;
  width: 100%;
  height: 100%;
  background: #0B0B0F;
}

.video-stage__player {
  width: 100%;
  height: 100%;
}

.video-stage__loading {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--ea-text-3);
  font-size: 14px;
}
</style>

<style>
/*
 * 原生字幕层默认贴着视频底边，会被 xgplayer 的控制条压住。
 * 整层上移 48px（控制条高度），多行字幕会向上生长，不影响其它控件。
 * 目前 Chromium / Safari 支持这个伪元素；Firefox 保持默认位置。
 */
.video-stage video::-webkit-media-text-track-container {
  transform: translateY(-48px);
}

/* 片源字幕没有样式，用半透明底保证在亮画面上也能读清 */
.video-stage video::cue {
  background: rgba(0, 0, 0, .62);
  color: #fff;
  font-size: 100%;
  line-height: 1.35;
}
</style>
