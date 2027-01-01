let context: AudioContext | undefined;

/**
 * 새 주문 알림음("띵동"). 브라우저는 사용자가 화면을 한 번이라도 누르기 전에는 소리를 막는다.
 * 막혔거나 지원하지 않으면 조용히 넘어간다.
 */
export function playNewOrderSound(): void {
  if (typeof AudioContext === "undefined") return;
  context ??= new AudioContext();
  const audio = context;
  audio
    .resume()
    .then(() => {
      [880, 660].forEach((frequency, index) => {
        const startAt = audio.currentTime + index * 0.25;
        const oscillator = audio.createOscillator();
        const gain = audio.createGain();
        oscillator.frequency.value = frequency;
        gain.gain.setValueAtTime(0.3, startAt);
        gain.gain.exponentialRampToValueAtTime(0.001, startAt + 0.4);
        oscillator.connect(gain).connect(audio.destination);
        oscillator.start(startAt);
        oscillator.stop(startAt + 0.4);
      });
    })
    .catch(() => undefined);
}
