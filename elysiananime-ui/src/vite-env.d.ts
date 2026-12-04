/// <reference types="vite/client" />

/** 构建签名，由 vite.config.ts 在编译期注入 */
declare const __BUILD_INFO__: {
    /** 版本号：APP_VERSION > git describe > package.json */
    version: string;
    /** 提交短哈希，工作区有未提交改动时带 +dirty 后缀 */
    commit: string;
    /** 构建时间，格式 YYYY-MM-DD HH:mm */
    time: string;
};
