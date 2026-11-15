/* Aus novaAsciiJellies.ts (Nova-E2E-Web-App) durch Entfernen der TypeScript-Typen erzeugt (node:module stripTypeScriptTypes),
   sonst unverändert; nur die Schlüsselwörter "export" entfernt, damit es als normales Skript läuft. */
/*
 * NovaE2E
 * Copyright (C) 2026 Avegando AI Labs LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 *
 */

/*
 * NovaE2E: jellyfish made only of text characters (Joe, 14.11.2026).
 * Every frame each jellyfish is laid onto a character grid: a dense dome of letters, digits and symbols, a ruffled rim,
 * short oral arms and long thin tentacles that follow the movement with a delay. Characters flicker (each cell changes
 * its character at its own moment), the bell pulses (contracts, pushes, glides) and a few cells light up inverted.
 * Silver and grey on black only. No images, gradients or drawn shapes: everything on the canvas is fillText.
 * Battery: limited frames per second, stops while the page is hidden, a single still frame with reduced motion.
 * Joe, 15.11.2026: clearly more visible - brighter characters with more contrast, larger jellyfish, a stronger pulse
 * (the bell squeezes harder and lights up while it squeezes) and tentacles that swing wider and faster.
 */

                                   
                                     
                   
                          
              
                                                 
                  
                                                  
                  
                               
                   
                                                                     
                         
                                                                      
                
                                                                                                              
               
 

const DEFAULTS                   = {
  fontSize: 11,
  fps: 18,
  opacity: 1,
  density: 4.4,
  maxCount: 6,
  size: [0.12, 0.2],
  dots: true,
  swim: 0,
};

// characters by role (bell: dense letters and digits; arms: medium; tentacles: thin)
const BELL_HIGH = 'S8X%@#0&';
const BELL_MID = 'XtoS%x8s';
const BELL_LOW = "to:%'.";
const ARM = 'ot:%:x';
const TENTACLE = ":.':'|";
const LEVELS = 7;

                    
                                      
                                       
              
               
                
 

                 
            
            
            
                  
                
                 
                
                
                 
                        
               
                                                                                            
             
                 
              
              
             
             
 

                
            
            
            
            
 

const hash = (a        , b        )         => {
  let h = Math.imul(a ^ 0x9e3779b9, 0x85ebca6b) ^ Math.imul(b + 0x632be5ab, 0xc2b2ae35);
  h ^= h >>> 15;
  h = Math.imul(h, 0x2c1b3c6d);
  h ^= h >>> 12;
  return (h >>> 0) / 4294967296;
};

function makeJelly(W        , H        , o                  , rnd              , anywhere         )        {
  const short = Math.min(W, H);
  const r = short * (o.size[0] + rnd() * (o.size[1] - o.size[0]));
  const nT = 7 + Math.floor(rnd() * 5);
  const tentacles             = [];
  for (let i = 0; i < nT; i++) {
    tentacles.push({
      base: -0.92 + (1.84 * (i + 0.5)) / nT + (rnd() - 0.5) * 0.12,
      length: 2.6 + rnd() * 1.8,
      amp: 0.38 + rnd() * 0.32,
      wave: 1.6 + rnd() * 1.4,
      phase: rnd() * Math.PI * 2,
    });
  }
  const nA = 3 + Math.floor(rnd() * 2);
  const arms           = [];
  for (let i = 0; i < nA; i++) {
    arms.push(-0.32 + (0.64 * (i + 0.5)) / nA);
  }
  const heading = (rnd() - 0.5) * 1.1;
  // swimming: the speed is set so that a jellyfish crosses the screen height in about o.swim seconds on average
  // (0.67 = mean push of one pulse cycle, see step)
  const crossing = o.swim > 0 ? o.swim * (0.85 + rnd() * 0.45) : 0;
  return {
    x: W * (0.08 + rnd() * 0.84),
    y: anywhere ? rnd() * H : H + r * (1.5 + rnd() * 2),
    r,
    heading,
    speed: crossing > 0 ? H / crossing / 0.67 : short * (0.012 + rnd() * 0.012),
    period: 2.8 + rnd() * 1.8,
    phase: rnd(),
    shade: 0.85 + rnd() * 0.15,
    arms,
    tentacles,
    seed: Math.floor(rnd() * 1e9),
    h0: heading * 0.7,
    wander: 0.35 + rnd() * 0.25,
    wf1: 0.05 + rnd() * 0.04,
    wf2: 0.11 + rnd() * 0.06,
    p1: rnd() * Math.PI * 2,
    p2: rnd() * Math.PI * 2,
  };
}

/** Starts the character jellyfish on the canvas and returns a function that stops them. */
function startAsciiJellies(canvas                   , options                            = {})             {
  const o                   = {...DEFAULTS, ...options};
  const cx = canvas.getContext('2d');
  if (!cx) {
    return () => {};
  }
  let seed = 1234567;
  const rnd = () => {
    seed = (Math.imul(seed, 1103515245) + 12345) >>> 0;
    return seed / 4294967296;
  };
  const reduce = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  let W = 0;
  let H = 0;
  let cw = 7;
  let ch = 12;
  let cols = 0;
  let rows = 0;
  let level = new Uint8Array(0);
  let kind = new Uint8Array(0);
  let jellies          = [];
  let dashes         = [];
  let dotLayer                           = null;
  const colours           = [];
  for (let i = 0; i < LEVELS; i++) {
    const f = i / (LEVELS - 1);
    const c = Math.round(158 + 88 * f);
    colours.push(`rgba(${c}, ${c + 4}, ${c + 8}, ${(0.32 + 0.68 * f) * o.opacity})`);
  }
  const glintFill = `rgba(236, 240, 244, ${0.95 * o.opacity})`;
  const font = `${o.fontSize}px ui-monospace, "SF Mono", Menlo, Consolas, "Liberation Mono", monospace`;

  const layout = () => {
    W = Math.max(1, canvas.clientWidth);
    H = Math.max(1, canvas.clientHeight);
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    canvas.width = Math.round(W * dpr);
    canvas.height = Math.round(H * dpr);
    cx.setTransform(dpr, 0, 0, dpr, 0, 0);
    cx.font = font;
    cw = Math.ceil(cx.measureText('M').width) + 1;
    ch = Math.round(o.fontSize * 1.18);
    cols = Math.ceil(W / cw) + 1;
    rows = Math.ceil(H / ch) + 1;
    level = new Uint8Array(cols * rows);
    kind = new Uint8Array(cols * rows);
    const count = Math.max(1, Math.min(o.maxCount, Math.round((W * H * o.density) / 1e6)));
    jellies = [];
    for (let i = 0; i < count; i++) {
      jellies.push(makeJelly(W, H, o, rnd, true));
    }
    dashes = [];
    dotLayer = null;
    if (o.dots) {
      for (let i = 0; i < 14; i++) {
        dashes.push({x: rnd() * W, y: rnd() * H, n: 1 + Math.floor(rnd() * 3), v: 4 + rnd() * 8});
      }
      dotLayer = document.createElement('canvas');
      dotLayer.width = canvas.width;
      dotLayer.height = canvas.height;
      const d = dotLayer.getContext('2d');
      if (d) {
        d.setTransform(dpr, 0, 0, dpr, 0, 0);
        d.fillStyle = `rgba(200, 206, 212, ${0.07 * o.opacity})`;
        for (let y = 0; y < rows; y += 2) {
          for (let x = 0; x < cols; x += 2) {
            d.fillRect(x * cw + cw / 2, y * ch + ch / 2, 1, 1);
          }
        }
      }
    }
  };

  // writes brightness (0..1) of one role into the grid, keeps the brighter value
  const put = (px        , py        , b        , k        ) => {
    const gx = Math.floor(px / cw);
    const gy = Math.floor(py / ch);
    if (gx < 0 || gy < 0 || gx >= cols || gy >= rows || b <= 0.04) {
      return;
    }
    const i = gy * cols + gx;
    const l = Math.min(LEVELS - 1, Math.max(1, Math.round(b * (LEVELS - 1))));
    if (l > level[i]) {
      level[i] = l;
      kind[i] = k;
    }
  };

  const drawJelly = (j       , t        ) => {
    const cyc = (t / j.period + j.phase) % 1;
    // contraction: fast squeeze in the first third of the cycle, then a slow release
    const c = cyc < 0.32 ? Math.sin((cyc / 0.32) * Math.PI) ** 2 : 0;
    const rx = j.r * (1 - 0.2 * c);
    const ry = j.r * 0.82 * (1 + 0.15 * c);
    const skirt = j.r * 0.2 * (1 - 0.45 * c);
    const cos = Math.cos(j.heading);
    const sin = Math.sin(j.heading);
    const world = (u        , v        )                   => [j.x + u * cos - v * sin, j.y + u * sin + v * cos];
    // bell and rim: sample the grid cells around the jelly and map them into its own frame
    const reach = j.r * 1.15;
    const x0 = Math.max(0, Math.floor((j.x - reach) / cw));
    const x1 = Math.min(cols - 1, Math.ceil((j.x + reach) / cw));
    const y0 = Math.max(0, Math.floor((j.y - reach) / ch));
    const y1 = Math.min(rows - 1, Math.ceil((j.y + reach) / ch));
    for (let gy = y0; gy <= y1; gy++) {
      for (let gx = x0; gx <= x1; gx++) {
        const dx = gx * cw + cw / 2 - j.x;
        const dy = gy * ch + ch / 2 - j.y;
        const u = dx * cos + dy * sin;
        const v = -dx * sin + dy * cos;
        let b = 0;
        if (v <= 0) {
          const e = (u / rx) ** 2 + (v / ry) ** 2;
          if (e <= 1) {
            const top = Math.min(1, -v / ry);
            b = 0.52 + 0.36 * top + (e > 0.7 ? 0.22 : 0) + 0.12 * hash(gx * 7 + gy, j.seed + Math.floor(t * 3));
            // lowest part of the bell a little darker, like the inside of a dome seen in water
            if (v > -0.28 * ry && Math.abs(u) < 0.7 * rx) {
              b *= 0.8;
              if (hash(gx, gy + j.seed) < 0.1) {
                b = 0;
              }
            }
          }
        } else if (v <= skirt * (0.6 + 0.4 * Math.abs(Math.sin((u / rx) * 7 + t * 1.6)))) {
          if (Math.abs(u) <= rx * (1 - (0.14 * v) / Math.max(1, skirt))) {
            b = 0.55 + 0.16 * hash(gx + j.seed, gy);
          }
        }
        if (b > 0) {
          // the bell lights up while it squeezes: the pulse is visible in brightness, not only in shape
          put(gx * cw + 1, gy * ch + 1, Math.min(1, b * j.shade * (1 + 0.22 * c)), 1);
        }
      }
    }
    // oral arms: short and thick, slow ripples
    const armLen = j.r * (1.35 + 0.4 * c);
    for (const a of j.arms) {
      for (let s = 0; s < armLen; s += ch * 0.7) {
        const f = s / armLen;
        const u = a * rx + j.r * 0.3 * f * Math.sin(t * 1.6 - s / (j.r * 0.3) + a * 9);
        const w = (1 - f * 0.55) * cw * 1.3;
        for (const off of [-w, 0, w]) {
          const [px, py] = world(u + off, skirt + s);
          put(px, py, (0.62 - 0.26 * f) * j.shade, 2);
        }
      }
    }
    // long tentacles: they follow the swimming with a delay (the wave runs down, the tip swings widest)
    for (const tn of j.tentacles) {
      const len = j.r * tn.length * (1 - 0.2 * c);
      for (let s = 0; s < len; s += ch * 0.62) {
        const f = s / len;
        if (hash(Math.floor(s), j.seed + Math.round(tn.base * 100)) < 0.12 * f) {
          continue;
        }
        const u = tn.base * rx * (1 - 0.26 * c) + j.r * tn.amp * f ** 1.4 * Math.sin(t * 2.3 - f * tn.wave * Math.PI + tn.phase);
        const [px, py] = world(u, skirt + s);
        put(px, py, (0.56 - 0.3 * f) * j.shade, 3);
      }
    }
    return c;
  };

  const step = (j       , dt        , c        , t        ) => {
    // every squeeze of the bell gives a push, then the jellyfish glides on
    const v = j.speed * (o.swim > 0 ? 0.45 + 1.4 * c : 0.25 + 1.8 * c);
    j.x += Math.sin(j.heading) * v * dt;
    j.y -= Math.cos(j.heading) * v * dt;
    if (o.swim > 0) {
      // calm, curved path across the whole screen; near a side edge it turns gently back towards the middle
      const back = j.x < W * 0.12 ? 0.55 : j.x > W * 0.88 ? -0.55 : 0;
      const target = j.h0 + j.wander * Math.sin(t * j.wf1 + j.p1) + 0.16 * Math.sin(t * j.wf2 + j.p2) + back;
      j.heading += (Math.max(-1.15, Math.min(1.15, target)) - j.heading) * Math.min(1, dt * 0.6);
    } else {
      j.heading += Math.sin(j.phase * 40 + j.y * 0.002) * 0.05 * dt;
    }
    if (j.y < -j.r * 4.5 || j.x < -j.r * 3 || j.x > W + j.r * 3) {
      Object.assign(j, makeJelly(W, H, o, rnd, false));
    }
  };

  const render = (t        , dt        ) => {
    level.fill(0);
    for (const j of jellies) {
      const c = drawJelly(j, t);
      if (dt > 0) {
        step(j, dt, c, t);
      }
    }
    cx.clearRect(0, 0, W, H);
    if (dotLayer) {
      cx.save();
      cx.setTransform(1, 0, 0, 1, 0, 0);
      cx.drawImage(dotLayer, 0, 0);
      cx.restore();
      cx.fillStyle = colours[2];
      for (const d of dashes) {
        cx.fillText('-'.repeat(d.n).split('').join(' '), d.x, d.y);
        d.x -= d.v * dt;
        if (d.x < -40) {
          d.x = W + 20;
          d.y = rnd() * H;
        }
      }
    }
    cx.textBaseline = 'top';
    const tick = Math.floor(t * 5);
    for (let l = 1; l < LEVELS; l++) {
      cx.fillStyle = colours[l];
      for (let i = 0; i < level.length; i++) {
        if (level[i] !== l) {
          continue;
        }
        // each cell changes its character at its own moment: flicker without everything jumping at once
        const own = Math.floor(hash(i, 7) * 5);
        const hsh = hash(i, Math.floor((tick + own) / 2));
        const k = kind[i];
        const set = k === 1 ? (l >= 5 ? BELL_HIGH : l >= 3 ? BELL_MID : BELL_LOW) : k === 2 ? ARM : TENTACLE;
        const chr = set[Math.floor(hsh * set.length)];
        const x = (i % cols) * cw;
        const y = Math.floor(i / cols) * ch;
        if (k === 1 && l >= 4 && hash(i, Math.floor(t * 1.5)) < 0.09) {
          cx.fillStyle = glintFill;
          cx.fillRect(x, y + 1, cw - 1, ch - 2);
          cx.fillStyle = '#0a0c0f';
          cx.fillText(chr, x, y + 1);
          cx.fillStyle = colours[l];
        } else {
          cx.fillText(chr, x, y + 1);
        }
      }
    }
  };

  layout();
  let raf = 0;
  let last = 0;
  let start = 0;
  let stopped = false;
  const frameMs = 1000 / o.fps;
  const loop = (now        ) => {
    if (stopped) {
      return;
    }
    raf = requestAnimationFrame(loop);
    if (!start) {
      start = now;
      last = now;
    }
    if (now - last < frameMs) {
      return;
    }
    const dt = Math.min(0.1, (now - last) / 1000);
    last = now;
    render((now - start) / 1000 + 4, dt);
  };
  const resize = typeof ResizeObserver === 'function' ? new ResizeObserver(() => {
    layout();
    if (reduce) {
      render(6.3, 0);
    }
  }) : undefined;
  resize?.observe(canvas);
  const onVisibility = () => {
    if (reduce) {
      return;
    }
    if (document.hidden) {
      cancelAnimationFrame(raf);
    } else if (!stopped) {
      last = 0;
      start = 0;
      raf = requestAnimationFrame(loop);
    }
  };
  document.addEventListener('visibilitychange', onVisibility);
  canvas.dataset.novaJellies = String(jellies.length);
  if (reduce) {
    render(6.3, 0);
  } else {
    raf = requestAnimationFrame(loop);
  }
  return () => {
    stopped = true;
    cancelAnimationFrame(raf);
    resize?.disconnect();
    document.removeEventListener('visibilitychange', onVisibility);
  };
}
