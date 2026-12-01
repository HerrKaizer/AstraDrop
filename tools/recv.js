// Connects to the phone and measures how fast it receives; prints Mbps per second and overall.
// Usage: node recv.js <phone ip> <port>
const net = require('net');
const [host, port] = [process.argv[2], +process.argv[3]];
let total = 0, t0 = 0, last = 0, lastBytes = 0;
const s = net.connect(port, host, () => { t0 = last = Date.now(); });
s.on('data', d => {
  total += d.length;
  const now = Date.now();
  if (now - last >= 1000) {
    console.log(`${((total - lastBytes) * 8 / ((now - last) / 1000) / 1e6).toFixed(0)} Mbps`);
    last = now; lastBytes = total;
  }
});
s.on('close', () => {
  const secs = (Date.now() - t0) / 1000;
  if (secs > 0) console.log(`total ${(total / 1e6).toFixed(0)} MB in ${secs.toFixed(1)} s = ${(total * 8 / secs / 1e6).toFixed(0)} Mbps = ${(total / secs / 1e6).toFixed(1)} MB/s`);
});
s.on('error', e => console.log('error', e.message));
