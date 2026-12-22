import type { Client } from "../base/BaseTwilio";
import Domain from "../base/Domain";
import V3 from "./intelligence/V3";

/** Domain required by the generated Intelligence v3 test client. */
class IntelligenceBase extends Domain {
  constructor(twilio: Client) {
    super(twilio, "https://intelligence.twilio.com");
  }

  get v3(): V3 {
    return new V3(this);
  }
}

export = IntelligenceBase;
