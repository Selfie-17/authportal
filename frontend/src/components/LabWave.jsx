import React, { useEffect, useRef, useState } from 'react';
import { createParticleWave } from './particleWave';
import './LabWave.css';

// Project a rippling grid into the lower part of the panel. The shallow
// dashboard banner shows a closer, still view of the same surface.
function drawWave(ctx, width, height, time, compact) {
  const rows = height < 240 ? 26 : 52;
  const columns = Math.max(48, Math.ceil(width / 8));
  const phase = time * 0.00038;
  const tilt = 0.55 * Math.sin(phase);
  const swell = 0.046 * Math.cos(phase * 0.83);
  const ink = ctx.createLinearGradient(0, 0, width, 0);
  ink.addColorStop(0, compact ? '#4174e5' : '#66eaff');
  ink.addColorStop(0.54, compact ? '#2362cf' : '#88beff');
  ink.addColorStop(1, compact ? '#477adc' : '#bcb9ff');
  ctx.clearRect(0, 0, width, height);
  ctx.strokeStyle = ink;
  ctx.fillStyle = compact ? '#2862d7' : '#d2f6ff';

  // Draw the horizontal contours and connect them to the previous row.
  const lastY = new Float32Array(columns + 1);
  for (let row = 0; row <= rows; row++) {
    const depth = row / rows;
    const spread = 1 + depth * 0.65;
    const crossLines = new Path2D();
    ctx.beginPath();
    for (let column = 0; column <= columns; column++) {
      const u = column / columns - 0.5;
      const x = 0.5 + u * spread;
      const wave = 0.615 + 0.38 * depth
        + 0.12 * Math.sin(6.4 * x - 4.5 * depth - 0.75 + tilt)
        + 0.042 * Math.sin(10 * x + 2.4 * depth + phase * 0.65)
        + swell * Math.cos(4 * x - 3 * depth);
      const y = height * (compact ? (wave - 0.47) * 1.85 : wave);
      const px = x * width;
      ctx.lineTo(px, y);
      if (row && column % 2 === 0) {
        crossLines.moveTo(px - u * 0.65 * width / rows, lastY[column]);
        crossLines.lineTo(px, y);
      }
      lastY[column] = y;
      if (column % 2 === 0 && row % 2 === 0) {
        const pulse = Math.max(0, Math.cos(column * 23 + row * 7 - phase * 2)) ** 12;
        const size = (height < 240 ? 0.9 : 1.3) + pulse * 1.8;
        ctx.globalAlpha = 0.42 + pulse * 0.55;
        ctx.fillRect(px - size / 2, y - size / 2, size, size);
      }
    }
    ctx.lineWidth = 0.8;
    ctx.globalAlpha = 0.24 + 0.28 * (1 - depth);
    ctx.stroke();
    ctx.globalAlpha = 0.19;
    ctx.stroke(crossLines);
  }
  ctx.globalAlpha = 1;
}

export default function LabWave({ compact = false, particles = false }) {
  const canvas = useRef(null);
  const elapsed = useRef(0);
  const draw = useRef(null);
  const [paused, setPaused] = useState(false);

  useEffect(() => {
    const element = canvas.current;
    const ctx = element.getContext('2d');
    if (!ctx) return;
    const observer = new ResizeObserver(() => {
      const width = element.clientWidth;
      const height = element.clientHeight;
      if (!width || !height) {
        draw.current = null;
        return;
      }
      const scale = Math.min(window.devicePixelRatio, 2);
      element.width = Math.round(width * scale);
      element.height = Math.round(height * scale);
      ctx.setTransform(scale, 0, 0, scale, 0, 0);
      draw.current = particles
        ? createParticleWave(ctx, width, height)
        : time => drawWave(ctx, width, height, time, compact);
      draw.current(elapsed.current);
    });
    observer.observe(element);
    return () => {
      observer.disconnect();
      draw.current = null;
    };
  }, [compact, particles]);

  // Pausing only stops the clock. Keep the exact frame and its buffers.
  useEffect(() => {
    if (compact || paused) return;
    const motion = window.matchMedia('(prefers-reduced-motion: reduce)');
    const interval = particles ? 1000 / 60 - 0.5 : 1000 / 30;
    let frame;
    let previous;

    function tick(now) {
      if (draw.current && now - previous >= interval) {
        elapsed.current += Math.min(now - previous, 100);
        previous = now;
        draw.current(elapsed.current);
      }
      frame = requestAnimationFrame(tick);
    }

    function playback() {
      cancelAnimationFrame(frame);
      if (!motion.matches && !document.hidden) {
        previous = performance.now();
        frame = requestAnimationFrame(tick);
      }
    }

    playback();
    motion.addEventListener('change', playback);
    document.addEventListener('visibilitychange', playback);
    return () => {
      motion.removeEventListener('change', playback);
      document.removeEventListener('visibilitychange', playback);
      cancelAnimationFrame(frame);
    };
  }, [compact, particles, paused]);

  const label = paused ? 'Play animation' : 'Pause animation';
  return (
    <>
      <canvas className="lab-wave" ref={canvas} aria-hidden="true" />
      {!compact && (
        <button type="button" className="wave-toggle" aria-label={label} title={label}
          onClick={() => setPaused(value => !value)}>
          <svg aria-hidden="true" width="18" height="18" viewBox="0 0 20 20" fill="currentColor">
            <path d={paused ? 'M6 3l11 7-11 7z' : 'M5 4h3v12H5zm7 0h3v12h-3z'} />
          </svg>
        </button>
      )}
    </>
  );
}
