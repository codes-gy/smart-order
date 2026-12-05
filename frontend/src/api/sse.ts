/**
 * text/event-stream 파서. 브라우저 EventSource는 Authorization 헤더를 못 붙여서(백엔드 SSE는 JWT 인증 필요)
 * fetch 스트림으로 읽고 이 파서로 이벤트를 나눈다. 순수 함수라 단위 테스트로 형식을 고정한다.
 */
export interface SseEvent {
  event: string;
  data: string;
}

/**
 * 버퍼에서 완성된 이벤트(빈 줄로 끝난 블록)만 꺼내고, 아직 덜 온 나머지를 rest로 돌려준다.
 * 이벤트 이름이 없으면 "message". 여러 data 줄은 \n으로 잇는다. ':'로 시작하는 주석 줄은 무시한다.
 */
export function parseSseBuffer(buffer: string): { events: SseEvent[]; rest: string } {
  const normalized = buffer.replace(/\r\n?/g, "\n");
  const blocks = normalized.split("\n\n");
  const rest = blocks.pop() ?? "";
  const events: SseEvent[] = [];

  for (const block of blocks) {
    let event = "message";
    const data: string[] = [];
    for (const line of block.split("\n")) {
      if (!line || line.startsWith(":")) continue;
      const colon = line.indexOf(":");
      const field = colon === -1 ? line : line.slice(0, colon);
      const value = colon === -1 ? "" : line.slice(colon + 1).replace(/^ /, "");
      if (field === "event") event = value;
      else if (field === "data") data.push(value);
    }
    if (data.length > 0) events.push({ event, data: data.join("\n") });
  }
  return { events, rest };
}
