import { describe, expect, it } from "vitest";
import { parseSseBuffer } from "@/api/sse";

describe("parseSseBuffer — 백엔드 OrderEventPublisher가 보내는 text/event-stream 형식", () => {
  it("이름 있는 이벤트(message, ping)를 나누고 덜 온 블록은 rest로 남긴다", () => {
    const chunk =
      'event:message\ndata:{"orderId":"1","status":"ACCEPTED"}\n\n' +
      "event:ping\ndata:ping\n\n" +
      "event:message\ndata:{\"orderId\"";

    const { events, rest } = parseSseBuffer(chunk);

    expect(events).toEqual([
      { event: "message", data: '{"orderId":"1","status":"ACCEPTED"}' },
      { event: "ping", data: "ping" },
    ]);
    expect(rest).toBe('event:message\ndata:{"orderId"');
  });

  it("CRLF 줄바꿈, 이름 없는 이벤트, 주석 줄, 여러 data 줄을 처리한다", () => {
    const { events } = parseSseBuffer(": comment\r\ndata: a\r\ndata: b\r\n\r\n");

    expect(events).toEqual([{ event: "message", data: "a\nb" }]);
  });
});
