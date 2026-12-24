// Map accumulated light to electric blue, cyan and a pale luminous core.
// Use a view over RGBA bytes so a single write colors each output pixel.
function makePalette() {
  const rgba = new Uint8ClampedArray(256 * 4);
  for (let i = 0; i < 256; i++) {
    const light = i / 255;
    rgba[i * 4] = 6 + 82 * light ** 3;
    rgba[i * 4 + 1] = 92 + 153 * light;
    rgba[i * 4 + 2] = 255;
    rgba[i * 4 + 3] = i;
  }
  return new Uint32Array(rgba.buffer);
}

const palette = makePalette();

// Accumulate subpixel points into reusable buffers. Compositing the entire
// field at once avoids tens of thousands of canvas state changes per frame.
function lightField(width, height) {
  const buffer = document.createElement('canvas');
  buffer.width = width;
  buffer.height = height;
  const ctx = buffer.getContext('2d');
  const image = ctx.createImageData(width, height);
  const pixels = new Uint32Array(image.data.buffer);
  const light = new Uint8ClampedArray(width * height);

  function add(x, y, energy) {
    const left = Math.floor(x);
    const top = Math.floor(y);
    if (left < 0 || left >= width - 1 || top < 0 || top >= height - 1) return;
    const index = top * width + left;
    const dx = x - left;
    const dy = y - top;
    light[index] += energy * (1 - dx) * (1 - dy);
    light[index + 1] += energy * dx * (1 - dy);
    light[index + width] += energy * (1 - dx) * dy;
    light[index + width + 1] += energy * dx * dy;
  }

  function render() {
    for (let i = 0; i < pixels.length; i++) pixels[i] = palette[light[i]];
    light.fill(0);
    ctx.putImageData(image, 0, 0);
    return buffer;
  }

  return { add, render };
}

export function createParticleWave(ctx, width, height) {
  // Only allocate pixels for the lower portion of the artwork.
  const top = Math.floor(height * 0.37);
  const scale = Math.min(ctx.getTransform().a, 1.5);
  const w = Math.ceil(width * scale);
  const h = Math.ceil((height - top) * scale);
  const points = lightField(w, h);
  const bloom = lightField(Math.ceil(w / 4), Math.ceil(h / 4));
  const count = Math.min(46000, Math.max(3800, Math.round(width * height / 12)));

  // Reproducible, irregular samples keep the surface continuous through
  // pause and resize. Precompute the spatial part of each harmonic once.
  let seed = 7531;
  const random = () => ((seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0) / 4294967296);
  const stride = 10;
  const particles = new Float32Array(count * stride);
  for (let i = 0; i < particles.length; i += stride) {
    const x = random() * 1.08 - 0.04;
    const depth = random();
    const floating = i < particles.length / 170;
    const a = 6.5 * x - 5.2 * depth - 0.72;
    const b = 10 * x + 2.4 * depth;
    const c = 5.9 * x - 13.8 * depth - 0.6;
    particles[i] = x;
    const offset = floating ? -random() * 0.17 : (random() - 0.5) * 0.007;
    particles[i + 1] = 0.61 + 0.4 * depth + offset;
    particles[i + 2] = Math.sin(a) * 0.12;
    particles[i + 3] = Math.cos(a) * 0.12;
    particles[i + 4] = Math.sin(b) * 0.047;
    particles[i + 5] = Math.cos(b) * 0.047;
    particles[i + 6] = Math.sin(c) * 0.048;
    particles[i + 7] = Math.cos(c) * 0.048;
    particles[i + 8] = (55 + 64 * depth + 330 * random() ** 3) * scale;
    particles[i + 9] = random() < (floating ? 0.26 : 0.012) ? 0.48 + depth * 0.44 : 0;
  }

  return (time) => {
    const t = time * 0.0004;
    const roll = 0.55 * Math.sin(t);
    const ca = Math.cos(roll), sa = Math.sin(roll);
    const cb = Math.cos(t * 0.73), sb = Math.sin(t * 0.73);
    const cc = Math.cos(t * 0.87), sc = Math.sin(t * 0.87);
    const drift = 0.18 * Math.sin(t * 0.58);
    const p = particles;
    for (let i = 0; i < p.length; i += stride) {
      const x = (p[i] + drift * p[i + 3]) * w;
      const surface = p[i + 1] + p[i + 2] * ca + p[i + 3] * sa
        + p[i + 4] * cb + p[i + 5] * sb + p[i + 6] * cc - p[i + 7] * sc;
      const y = (surface * height - top) * scale;
      if (y < 0 || y >= h || x < 0 || x >= w) continue;
      const energy = p[i + 8] * Math.min(1, y / (0.09 * h));
      const radius = p[i + 9];
      points.add(x, y, energy);
      if (radius) {
        points.add(x - radius, y, energy * 0.38);
        points.add(x + radius, y, energy * 0.38);
        points.add(x, y - radius, energy * 0.38);
        points.add(x, y + radius, energy * 0.38);
      }
      bloom.add(x / 4, y / 4, energy * (0.068 + radius * 0.52));
    }
    ctx.clearRect(0, top, width, height - top);
    ctx.globalCompositeOperation = 'lighter';
    ctx.drawImage(points.render(), 0, top, width, height - top);
    ctx.drawImage(bloom.render(), 0, top, width, height - top);
  };
}
