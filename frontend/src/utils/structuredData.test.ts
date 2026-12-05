import { describe, expect, it } from "vitest";
import { serializeJsonLd } from "@/utils/structuredData";

describe("serializeJsonLd — 매장 관리자가 입력한 값이 <script> 밖으로 나가지 않게", () => {
  const malicious = { name: '카페</script><script>alert("x")</script>', address: "A & B" };

  it("결과 문자열에 < > & 원문자가 남지 않는다", () => {
    const html = serializeJsonLd(malicious);

    expect(html).not.toMatch(/[<>&]/);
    expect(html.toLowerCase()).not.toContain("</script");
  });

  it("JSON으로 다시 읽으면 원래 값과 같다", () => {
    expect(JSON.parse(serializeJsonLd(malicious))).toEqual(malicious);
  });

  it("고치기 전 방식(JSON.stringify만)은 </script>가 그대로 남는다", () => {
    expect(JSON.stringify(malicious)).toContain("</script>");
  });
});
