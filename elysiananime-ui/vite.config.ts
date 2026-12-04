import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import * as path from "node:path";
import { execSync } from "node:child_process";
import { readFileSync } from "node:fs";

/**
 * 读取 git 信息；没有 .git（例如解压源码构建）时返回空串，不能让构建失败
 */
const git = (cmd: string): string => {
  try {
    return execSync(cmd, {stdio: ['ignore', 'pipe', 'ignore']}).toString().trim();
  } catch {
    return '';
  }
}

const pkg = JSON.parse(readFileSync(path.resolve(__dirname, 'package.json'), 'utf-8'));

const pad = (n: number) => String(n).padStart(2, '0');
const now = new Date();

/**
 * 构建签名：版本 + 提交 + 构建时间。
 * 版本优先级：APP_VERSION 环境变量 > git describe > package.json
 */
const buildInfo = {
  version: (process.env.APP_VERSION || '').trim()
      || git('git describe --tags --always')
      || pkg.version
      || 'dev',
  commit: (git('git rev-parse --short HEAD') || 'unknown')
      // -uno：只看已跟踪文件的改动，release/*.tar、本地缓存这类未跟踪文件不该算脏
      + (git('git status --porcelain -uno') ? '+dirty' : ''),
  time: `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}`,
};

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [vue()],
  base: './',
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src'),
    },
  },
  define: {
    // 编译期常量：前端零成本拿到当前构建号，用来确认部署是否真的生效
    __BUILD_INFO__: JSON.stringify(buildInfo),
  },
  server: {
    port: 8086,
    proxy: {
      '/api': {
        target: 'http://localhost:8088/api',
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\/api/, ''),
      }
    }
  }
})
