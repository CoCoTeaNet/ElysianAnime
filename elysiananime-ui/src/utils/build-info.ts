/**
 * 构建签名：由 vite.config.ts 在编译期通过 define 注入。
 * 生产包与本地 dev 都能拿到，用于确认「线上跑的是哪次构建」。
 */
export interface BuildInfo {
    /** 版本号：APP_VERSION > git describe > package.json */
    version: string;
    /** 提交短哈希，工作区有未提交改动时带 +dirty */
    commit: string;
    /** 构建时间，格式 YYYY-MM-DD HH:mm */
    time: string;
}

const fallback: BuildInfo = {version: 'dev', commit: 'unknown', time: '-'};

export const buildInfo: BuildInfo = typeof __BUILD_INFO__ !== 'undefined' ? __BUILD_INFO__ : fallback;

/**
 * git describe 形如 `3.3.0-14-g865b2da`，去掉尾部 `-g<hash>`，
 * 避免在徽标里和单独的 commit 字段重复
 */
export function shortVersion(version: string): string {
    return version.replace(/-g[0-9a-f]{7,}$/i, '');
}
