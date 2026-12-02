import type { NextConfig } from "next";
import path from "path";

const backendUrl = (
  process.env.INTERNAL_BACKEND_URL || "http://localhost:8080"
).replace(/\/$/, "");

const nextConfig: NextConfig = {
  ...(process.env.DOCKER_BUILD === "true" ? { output: "standalone" as const } : {}),
  outputFileTracingRoot: path.join(__dirname),
  reactStrictMode: false,
  experimental: {
    cpus: 2,
  },
  async rewrites() {
    return [
      {
        source: "/api/:path*",
        destination: `${backendUrl}/api/:path*`,
      },
    ];
  },
};

export default nextConfig;
