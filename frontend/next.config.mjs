/** @type {import('next').NextConfig} */
const DEFAULT_INTERNAL_API_BASE = "http://127.0.0.1:8000/api";

function absoluteApiBase(value) {
  const normalized = (value ?? "").trim().replace(/\/$/, "");
  if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
    return normalized;
  }
  return "";
}

const apiProxyBase =
  absoluteApiBase(process.env.INTERNAL_API_BASE) ||
  absoluteApiBase(process.env.NEXT_PUBLIC_API_BASE) ||
  DEFAULT_INTERNAL_API_BASE;

const nextConfig = {
  // 代理后端 API，避免跨域
  async rewrites() {
    return [
      {
        source: "/api/:path*",
        destination: `${apiProxyBase}/:path*`,
      },
    ];
  },
};

export default nextConfig;
