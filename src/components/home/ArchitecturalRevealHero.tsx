"use client";

import React, { useState, useRef, useEffect, useCallback } from "react";
import Image from "next/image";
import { ArrowUpRight, ArrowDown } from "lucide-react";

interface ArchitecturalRevealHeroProps {
  onOpenConsultation?: () => void;
}

export function ArchitecturalRevealHero({
  onOpenConsultation,
}: ArchitecturalRevealHeroProps) {
  const videoRef = useRef<HTMLVideoElement>(null);
  const heroSectionRef = useRef<HTMLElement>(null);

  const [videoReady, setVideoReady] = useState(false);
  const [videoTier, setVideoTier] = useState<"desktop" | "mobile" | null>(null);

  // Select optimal resolution stream without downloading both mobile and 1080p assets
  useEffect(() => {
    const conn = (
      navigator as Navigator & {
        connection?: { saveData?: boolean; effectiveType?: string };
      }
    ).connection;
    const isConstrainedNetwork =
      Boolean(conn?.saveData) ||
      conn?.effectiveType === "slow-2g" ||
      conn?.effectiveType === "2g" ||
      conn?.effectiveType === "3g";
    const isMobileViewport = window.innerWidth < 768;

    setVideoTier(isMobileViewport || isConstrainedNetwork ? "mobile" : "desktop");
  }, []);

  // Buffer cleanly behind the 1080p poster and preloader; start playback once ready
  useEffect(() => {
    const video = videoRef.current;
    const section = heroSectionRef.current;
    if (!video || !section || !videoTier) return;

    let isVisible = true;
    let bufferWaitTimer: ReturnType<typeof setTimeout> | undefined;
    let preloaderSafetyTimer: ReturnType<typeof setTimeout> | undefined;

    video.load();

    const hasEnoughBuffer = () => {
      if (video.readyState >= 4) return true;
      if (video.readyState >= 3 && video.buffered.length > 0) {
        return video.buffered.end(video.buffered.length - 1) >= 1.8;
      }
      return false;
    };

    const isPreloaderBlocking = () =>
      document.documentElement.dataset.archeonPreloader === "active";

    const tryStartPlayback = (forcePlay = false) => {
      if (!isVisible || document.hidden) return;
      if (isPreloaderBlocking() && !forcePlay) return;
      if (!forcePlay && !hasEnoughBuffer()) return;

      if (video.ended) {
        video.currentTime = 0;
      }
      if (video.paused) {
        video.play().catch(() => {
          // Handled gracefully if autoplay blocked
        });
      }
    };

    const handleCanPlay = () => {
      if (hasEnoughBuffer()) {
        tryStartPlayback();
        return;
      }
      if (!bufferWaitTimer) {
        bufferWaitTimer = setTimeout(() => {
          tryStartPlayback(true);
        }, 900);
      }
    };

    const handlePreloaderExit = () => {
      if (preloaderSafetyTimer) {
        clearTimeout(preloaderSafetyTimer);
        preloaderSafetyTimer = undefined;
      }
      if (video.readyState >= 3) {
        tryStartPlayback(hasEnoughBuffer());
      } else {
        handleCanPlay();
      }
    };

    if (isPreloaderBlocking()) {
      preloaderSafetyTimer = setTimeout(() => {
        tryStartPlayback(true);
      }, 2600);
    }

    const observer = new IntersectionObserver(
      ([entry]) => {
        isVisible = entry.isIntersecting;
        if (isVisible) {
          tryStartPlayback(video.readyState >= 3);
        } else if (!video.paused) {
          video.pause();
        }
      },
      { threshold: 0.05 }
    );

    observer.observe(section);

    const handleVisibility = () => {
      if (!document.hidden && isVisible) {
        tryStartPlayback(video.readyState >= 3);
      }
    };

    const handleCanPlayThrough = () => {
      setVideoReady(true);
      tryStartPlayback(true);
    };
    const handleProgress = () => tryStartPlayback();
    const handleEnded = () => {
      video.currentTime = 0;
      tryStartPlayback(true);
    };
    const handleStalled = () => {
      if (isVisible && !document.hidden && video.readyState >= 3) {
        tryStartPlayback(true);
      }
    };

    video.addEventListener("canplay", handleCanPlay);
    video.addEventListener("canplaythrough", handleCanPlayThrough);
    video.addEventListener("progress", handleProgress);
    video.addEventListener("ended", handleEnded);
    video.addEventListener("stalled", handleStalled);
    window.addEventListener("archeon:preloader-exit", handlePreloaderExit);
    document.addEventListener("visibilitychange", handleVisibility);

    return () => {
      observer.disconnect();
      if (bufferWaitTimer) clearTimeout(bufferWaitTimer);
      if (preloaderSafetyTimer) clearTimeout(preloaderSafetyTimer);
      video.removeEventListener("canplay", handleCanPlay);
      video.removeEventListener("canplaythrough", handleCanPlayThrough);
      video.removeEventListener("progress", handleProgress);
      video.removeEventListener("ended", handleEnded);
      video.removeEventListener("stalled", handleStalled);
      window.removeEventListener("archeon:preloader-exit", handlePreloaderExit);
      document.removeEventListener("visibilitychange", handleVisibility);
    };
  }, [videoTier]);

  const handleVideoCanPlay = useCallback(() => {
    setVideoReady(true);
  }, []);

  const scrollToProjects = useCallback(() => {
    const el = document.getElementById("projects");
    if (el) {
      el.scrollIntoView({ behavior: "smooth" });
    }
  }, []);

  return (
    <section
      ref={heroSectionRef}
      id="heroSection"
      className="relative w-full h-screen min-h-[720px] max-h-[1200px] pt-[80px] pb-6 sm:pb-8 overflow-hidden bg-[#0A0A0A] text-[#F2EFE9] flex flex-col justify-between select-none"
    >
      {/* =================================================================== */}
      {/* 1. FULL-BLEED BACKGROUND ARCHITECTURAL VIDEO LAYER                  */}
      {/* =================================================================== */}
      <div
        className="absolute inset-0 z-0 overflow-hidden bg-[#080808]"
        style={{ contain: "layout paint style" }}
      >
        {/* Immediate crisp 1080p first-frame poster while hero stream buffers cleanly */}
        <Image
          src="/hero-poster.webp"
          alt=""
          fill
          priority
          sizes="100vw"
          aria-hidden="true"
          className="object-cover object-center pointer-events-none select-none"
        />

        {/* Adaptive Hero Architectural Video (1080p enhanced cinematic on desktop, 720p lite on mobile/3G) */}
        <video
          ref={videoRef}
          id="bgHeroVideo"
          className={`relative z-[1] w-full h-full object-cover object-center transition-opacity duration-500 ${videoReady ? "opacity-100" : "opacity-0"
            }`}
          style={{
            transform: "translateZ(0)",
            backfaceVisibility: "hidden",
            willChange: "transform, opacity",
          }}
          loop
          muted
          playsInline
          poster="/hero-poster.webp"
          disablePictureInPicture
          disableRemotePlayback
          preload="auto"
          onPlaying={handleVideoCanPlay}
          onCanPlayThrough={handleVideoCanPlay}
        >
          {videoTier === "mobile" ? (
            <>
              <source src="/archeon_cinematic_homepage_mobile.mp4" type="video/mp4" />
              <source src="/archeon_cinematic_homepage_mobile.webm" type="video/webm" />
            </>
          ) : videoTier === "desktop" ? (
            <>
              <source src="/archeon_cinematic_homepage.mp4" type="video/mp4" />
              <source src="/archeon_cinematic_homepage.webm" type="video/webm" />
            </>
          ) : null}
        </video>

        {/* Refined Architectural Scrim: Rich left-to-right gradient fade ensuring supreme typography legibility */}
        <div
          className="pointer-events-none absolute inset-0 z-[2]"
          style={{
            background: `
              radial-gradient(
                circle at 100% 100%,
                rgba(6, 6, 6, 0.98) 0%,
                rgba(8, 8, 8, 0.85) 75px,
                rgba(10, 10, 10, 0.3) 125px,
                transparent 170px
              ),
              linear-gradient(
                90deg,
                rgba(5, 5, 5, 0.85) 0%,
                rgba(6, 6, 6, 0.68) 16%,
                rgba(6, 6, 6, 0.36) 28%,
                rgba(8, 8, 8, 0.0) 40%
              ),
              linear-gradient(
                180deg,
                rgba(8, 8, 8, 0.5) 0%,
                transparent 18%,
                transparent 78%,
                rgba(8, 8, 8, 0.65) 100%
              )
            `,
          }}
        />
      </div>

      {/* =================================================================== */}
      {/* 2. SUB-HEADER METADATA BAR                                         */}
      {/* =================================================================== */}
      {/* <div className="relative z-10 w-full px-4 sm:px-10 lg:px-14 pt-6 pb-4">
        <div className="flex flex-wrap items-center justify-between gap-y-2 gap-x-6 font-mono text-[10px] tracking-[0.22em] uppercase text-[#9A948A]">
          {/* Left Studio Location */}
      {/* <div className="flex items-center gap-2.5 text-[#B8894A]">
            <span className="w-1.5 h-1.5 rounded-full bg-[#C8621E] inline-block animate-pulse" />
            <span>ARCHEON STUDIO // NAGPUR</span>
          </div> */}

      {/* Center Coordinates & Tectonic Specs */}
      {/* <div className="hidden lg:flex items-center gap-8 text-[#8D8880]">
            <span className="flex items-center gap-2">
              <svg
                width="11"
                height="11"
                viewBox="0 0 24 24"
                fill="none"
                stroke="#B8894A"
                strokeWidth="1.6"
              >
                <circle cx="12" cy="12" r="9" />
                <polygon points="16.24 7.76 14.12 14.12 7.76 16.24 9.88 9.88 16.24 7.76" />
              </svg>
              21.1458° N, 79.0882° E
            </span>
            <span className="flex items-center gap-2">
              <svg
                width="11"
                height="11"
                viewBox="0 0 24 24"
                fill="none"
                stroke="#B8894A"
                strokeWidth="1.6"
              >
                <polygon points="12 2 2 7 12 12 22 7 12 2" />
                <polyline points="2 12 12 17 22 12" />
                <polyline points="2 17 12 22 22 17" />
              </svg>
              FORM · STRUCTURE · MATERIALITY
            </span>
            <span className="flex items-center gap-2">
              <svg
                width="11"
                height="11"
                viewBox="0 0 24 24"
                fill="none"
                stroke="#B8894A"
                strokeWidth="1.6"
              >
                <polyline points="15 3 21 3 21 9" />
                <polyline points="9 21 3 21 3 15" />
                <line x1="21" y1="3" x2="14" y2="10" />
                <line x1="3" y1="21" x2="10" y2="14" />
              </svg>
              1:1 TECTONIC SCALE
            </span>
          </div> */}

      {/* Right Established Year */}
      {/* <div className="text-[#B8894A]">EST. 2024</div>
        </div>
      </div> */}

      {/* =================================================================== */}
      {/* 3. MAIN LEFT HERO CONTENT                                           */}
      {/* =================================================================== */}
      <div className="relative z-10 w-full px-4 sm:px-10 lg:px-14 my-auto py-8 lg:py-12">
        <div className="relative max-w-[380px] sm:max-w-[410px] lg:max-w-[420px]">
          {/* Seamless feather-faded atmospheric backdrop (closest-side ensures zero visible box edges) */}
          <div
            className="pointer-events-none absolute -inset-y-16 -inset-x-12 sm:-inset-x-20 -z-10"
            style={{
              background:
                "radial-gradient(closest-side at 42% 50%, rgba(5, 5, 5, 0.58) 0%, rgba(5, 5, 5, 0.24) 55%, transparent 100%)",
            }}
          />

          {/* Hero Heading - 4-Line Editorial Serif Composition */}
          <h1 className="font-serif text-[34px] xs:text-[40px] sm:text-[48px] lg:text-[58px] xl:text-[64px] leading-[0.95] tracking-[-0.025em] [text-shadow:0_4px_24px_rgba(0,0,0,0.65)]">


            <span className="block font-normal text-[#F5F2EB]">
              Spaces
            </span>
            <span className="block font-semibold uppercase tracking-[-0.01em] text-[1.06em] leading-[0.92] bg-gradient-to-b from-[#EAD5B0] via-[#D4B480] to-[#B6925C] bg-clip-text text-transparent">
              DESIGNED
            </span>
            <span className="block font-serif italic font-normal text-[#F5F2EB] leading-[1.0]">
              Around the
            </span>
            <span className="block font-normal leading-[1.0]">
              <span className="bg-gradient-to-b from-[#E5CCA2] via-[#CEA972] to-[#B08A54] bg-clip-text text-transparent">
                Way You Live
              </span>
            </span>
          </h1>

          {/* Editorial Subcopy */}
          <p className="mt-5 sm:mt-6 max-w-[360px] sm:max-w-[390px] text-[13.5px] sm:text-[14.5px] lg:text-[15px] leading-[1.7] font-light text-[#C2BEB6] drop-shadow-[0_2px_12px_rgba(0,0,0,0.8)]">
            We design thoughtful architecture and interiors that bring together beauty,
            comfort, and functionality. From your first idea to the final details,
            we create spaces that feel truly yours.
          </p>
        </div>
      </div>

      {/* =================================================================== */}
      {/* 4. BOTTOM ROW: DOWNWARD CTA BUTTONS & ARCHITECTURAL DISCIPLINES     */}
      {/* =================================================================== */}
      <div className="relative z-10 w-full px-4 sm:px-10 lg:px-14 pb-8 pt-4 flex flex-col md:flex-row md:items-end justify-between gap-6">
        {/* Bottom-Left: Glassmorphic CTA Buttons */}
        <div className="flex flex-col sm:flex-row sm:items-center gap-3.5 sm:gap-4 w-full sm:w-auto">
          {/* Primary Glassmorphic Button: Discuss Your Project */}
          <button
            type="button"
            onClick={onOpenConsultation}
            className="group relative w-full sm:w-auto inline-flex items-center justify-between sm:justify-center gap-4 px-7 py-3.5 sm:py-4 rounded-full bg-[#15120E]/82 bg-gradient-to-r from-[#C6A779]/28 via-[#B68A4A]/22 to-[#C8621E]/18 hover:from-[#C6A779]/42 hover:via-[#B68A4A]/32 hover:to-[#C8621E]/28 border border-[#C6A779]/55 hover:border-[#C6A779] text-[#F2EFE9] font-['Outfit',sans-serif] text-[13px] sm:text-[13.5px] font-medium tracking-[0.12em] uppercase shadow-[inset_0_1px_1px_rgba(255,255,255,0.35),0_8px_28px_rgba(0,0,0,0.45)] hover:shadow-[inset_0_1px_1px_rgba(255,255,255,0.55),0_12px_36px_rgba(182,138,74,0.4)] transition-all duration-300 hover:scale-[1.02] active:scale-[0.98] cursor-pointer overflow-hidden"
          >
            {/* Shimmer light reflection effect */}
            <span className="absolute inset-0 w-1/2 h-full bg-gradient-to-r from-transparent via-white/25 to-transparent -skew-x-12 -translate-x-full group-hover:translate-x-[300%] transition-transform duration-1000 ease-out pointer-events-none" />

            <span className="relative z-10 pointer-events-none">Discuss Your Project</span>
            <span className="relative z-10 w-7 h-7 rounded-full bg-white/10 border border-white/25 flex items-center justify-center text-[#E0D8C3] group-hover:bg-[#C6A779] group-hover:text-black transition-all duration-300 group-hover:translate-x-0.5 group-hover:-translate-y-0.5 pointer-events-none">
              <ArrowUpRight size={14} strokeWidth={2.2} />
            </span>
          </button>

          {/* Secondary Glassmorphic Button: Explore Projects */}
          {/* <button
            type="button"
            onClick={scrollToProjects}
            className="group relative w-full sm:w-auto inline-flex items-center justify-between sm:justify-center gap-4 px-7 py-3.5 sm:py-4 rounded-full bg-white/[0.06] hover:bg-white/[0.12] backdrop-blur-2xl border border-white/20 hover:border-white/50 text-[#E8E5DF] hover:text-white font-['Outfit',sans-serif] text-[13px] sm:text-[13.5px] font-medium tracking-[0.12em] uppercase shadow-[inset_0_1px_1px_rgba(255,255,255,0.25),0_8px_32px_rgba(0,0,0,0.5)] hover:shadow-[inset_0_1px_1px_rgba(255,255,255,0.45),0_12px_40px_rgba(0,0,0,0.7)] transition-all duration-300 hover:scale-[1.02] active:scale-[0.98] cursor-pointer overflow-hidden"
          >
            {/* Shimmer light reflection effect */}
          {/* <span className="absolute inset-0 w-1/2 h-full bg-gradient-to-r from-transparent via-white/15 to-transparent -skew-x-12 -translate-x-full group-hover:translate-x-[300%] transition-transform duration-1000 ease-out pointer-events-none" />

            <span className="relative z-10">Explore Projects</span>
            <span className="relative z-10 w-7 h-7 rounded-full bg-white/[0.08] border border-white/15 flex items-center justify-center text-[#C6A779] group-hover:bg-white/25 group-hover:text-white transition-all duration-300 group-hover:translate-y-0.5">
              <ArrowDown size={14} className="text-[#C6A779] group-hover:text-white transition-colors" strokeWidth={2.2} />
            </span>
          </button> */}
        </div>

        {/* Bottom-Right: ArcheOn Atelier Brand Seal & Logo Badge */}
        <div className="relative z-20 self-start md:self-end flex items-center gap-3 px-4 py-2 rounded-full bg-[#060606] border border-[#B68A4A]/45 shadow-[0_12px_32px_rgba(0,0,0,0.9)]">
          <div className="relative w-7 h-7 sm:w-8 sm:h-8 flex items-center justify-center">
            <Image
              src="/brand-assets/logo-transparent.png"
              alt="ArcheOn Design Studio"
              width={34}
              height={34}
              priority
              className="object-contain drop-shadow-[0_0_10px_rgba(182,138,74,0.6)]"
            />
          </div>
          <div className="flex flex-col border-l border-white/20 pl-2.5 pr-1">
            <span className="font-['Cinzel',serif] text-[9.5px] font-semibold tracking-[0.24em] text-[#E0D8C3] uppercase">
              ArcheOn
            </span>
            <span className="font-mono text-[7.5px] tracking-[0.16em] text-[#B68A4A] uppercase">
              Ar. Mandar Bhalekar
            </span>
          </div>
        </div>
      </div>
    </section>
  );
}
