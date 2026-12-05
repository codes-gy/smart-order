import type { StoreDetail } from "@/types/store.types";

export interface LocalBusinessJsonLd {
  "@context": "https://schema.org";
  "@type": "CafeOrCoffeeShop";
  name: string;
  address: { "@type": "PostalAddress"; streetAddress: string };
  telephone: string;
  openingHours: string;
  geo: { "@type": "GeoCoordinates"; latitude: number; longitude: number };
}

/**
 * JSON-LD를 <script> 안에 넣을 문자열로 만든다. JSON.stringify만 하면 매장명·주소 같은 값에
 * `</script>`가 들어 있을 때 스크립트 태그가 닫혀 뒤 내용이 HTML로 해석된다(스크립트 주입).
 * `<`·`>`·`&`와 줄 구분자(U+2028/2029)를 유니코드 이스케이프로 바꿔도 JSON 값은 그대로다.
 */
export function serializeJsonLd(value: unknown): string {
  return JSON.stringify(value)
    .replace(/</g, "\\u003c")
    .replace(/>/g, "\\u003e")
    .replace(/&/g, "\\u0026")
    .replace(/\u2028/g, "\\u2028")
    .replace(/\u2029/g, "\\u2029");
}

/** PRD 5.1: 매장 상세 페이지 JSON-LD (LocalBusiness/CafeOrCoffeeShop 스키마) */
export function buildStoreJsonLd(store: StoreDetail): LocalBusinessJsonLd {
  return {
    "@context": "https://schema.org",
    "@type": "CafeOrCoffeeShop",
    name: store.name,
    address: { "@type": "PostalAddress", streetAddress: store.address },
    telephone: store.phoneNumber,
    openingHours: store.businessHours,
    geo: {
      "@type": "GeoCoordinates",
      latitude: store.location.lat,
      longitude: store.location.lng,
    },
  };
}
