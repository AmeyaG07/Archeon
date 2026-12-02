import type { NextConfig } from "next";
import path from "path";

const nextConfig: NextConfig = {
  ...(process.env.DOCKER_BUILD === "true" ? { output: "standalone" as const } : {}),
  outputFileTracingRoot: path.join(__dirname),
  reactStrictMode: false,
  experimental: {
    cpus: 2,
  },
};

export default nextConfig;
