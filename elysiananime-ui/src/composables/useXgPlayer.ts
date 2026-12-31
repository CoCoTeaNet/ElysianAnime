import Player, {Events} from "xgplayer";
import 'xgplayer/dist/index.min.css';

/** 音量 / 静音偏好：按浏览器记住上一次设置，下次打开沿用 */
const VOLUME_STORAGE_KEY = 'ea.playback.volume';
const MUTED_STORAGE_KEY = 'ea.playback.muted';
/** 没有保存过偏好时沿用 xgplayer 默认音量（0.6） */
const DEFAULT_VOLUME = 0.6;

interface VolumePref {
    volume: number;
    muted: boolean;
}

function readVolumePref(): VolumePref {
    try {
        const rawVolume = localStorage.getItem(VOLUME_STORAGE_KEY);
        const percent = rawVolume === null || rawVolume === '' ? NaN : Number(rawVolume);
        const volume = Number.isFinite(percent)
            ? Math.min(1, Math.max(0, percent / 100))
            : DEFAULT_VOLUME;
        return {volume, muted: localStorage.getItem(MUTED_STORAGE_KEY) === '1'};
    } catch (e) {
        // 隐私模式下 localStorage 可能不可用
        return {volume: DEFAULT_VOLUME, muted: false};
    }
}

/** 音量按 0~100 的整数存，避免浮点脏值；静音单独存，静音时仍保留原音量 */
function saveVolumePref(volume: number, muted: boolean) {
    try {
        localStorage.setItem(VOLUME_STORAGE_KEY, String(Math.round(Math.min(1, Math.max(0, volume)) * 100)));
        localStorage.setItem(MUTED_STORAGE_KEY, muted ? '1' : '0');
    } catch (e) {
        // 存不下只影响下次默认，不影响本次播放
    }
}

/**
 * xgplayer 实例封装：创建 / 销毁 / 切源。
 * 切集不销毁实例，只切 src（plan §5.3）。
 */
export function useXgPlayer() {
    let player: Player | null = null;

    const create = (el: HTMLElement, handlers: {
        onMetadata?: () => void;
        onEnded?: () => void;
        onError?: () => void;
        onPause?: () => void;
        onPlay?: () => void;
        onSeeked?: () => void;
        onTimeUpdate?: (currentTime: number, duration: number) => void;
    }, url: string) => {
        destroy();
        const pref = readVolumePref();
        const p = new Player({
            el: el,
            // 创建时就带源，避免空源触发初始化报错
            url: url,
            width: '100%',
            height: '100%',
            autoplay: true,
            video: {type: 'auto'},
            plugins: [],
            playbackRate: [0.5, 0.75, 1, 1.5, 2],
            pip: true,
            lastPlayTimeHideDelay: 5,
            // 音量跟随上次设置，避免每次打开浏览器都要重新调
            volume: pref.volume,
            // 快捷键统一由 PlaybackDialog 处理，关闭内置键盘插件避免同一按键触发两次
            keyShortcut: false
        });
        if (pref.muted) {
            p.muted = true;
        }
        // 拖动音量条、静音按钮、快捷键最终都会触发 media 的 volumechange，在这里统一落盘
        p.on(Events.VOLUME_CHANGE, () => saveVolumePref(p.volume, p.muted));
        if (handlers.onMetadata) {
            p.on(Events.LOADED_METADATA, () => handlers.onMetadata!());
        }
        if (handlers.onEnded) {
            p.on(Events.ENDED, () => handlers.onEnded!());
        }
        if (handlers.onError) {
            p.on(Events.ERROR, () => handlers.onError!());
        }
        if (handlers.onPause) {
            p.on(Events.PAUSE, () => handlers.onPause!());
        }
        if (handlers.onPlay) {
            p.on(Events.PLAY, () => handlers.onPlay!());
        }
        if (handlers.onSeeked) {
            p.on(Events.SEEKED, () => handlers.onSeeked!());
        }
        if (handlers.onTimeUpdate) {
            p.on(Events.TIME_UPDATE, () => handlers.onTimeUpdate!(
                Number(p.currentTime) || 0,
                Number(p.duration) || 0
            ));
        }
        player = p;
        return p;
    };

    const destroy = () => {
        if (player) {
            try {
                player.pause();
                player.destroy();
            } catch (e) {
                // 实例可能已销毁
            }
            player = null;
        }
    };

    const switchSrc = (url: string) => {
        if (player) {
            player.src = url;
        }
    };

    const get = () => player;

    return {create, destroy, switchSrc, get};
}
