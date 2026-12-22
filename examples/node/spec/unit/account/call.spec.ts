"use strict";
import nock from "nock";
import { CallInstance } from "../../../lib/rest/api/v2010/account/call";
import Twilio from "../../../lib/rest/Twilio";

describe("call", () => {
  const accountSid: string = "AC12345678123456781234567812345678";
  const authToken: string = "CR12345678123456781234567812345678";
  const twilio = new Twilio(accountSid, authToken);

  afterAll(() => {
    nock.cleanAll();
  });

  it("should create a call", () => {
    const scope = nock("http://api.twilio.com")
      .post("/2010-04-01/Accounts/123/Calls.json", {
        RequiredStringProperty: "radda radda",
        TestMethod: "post",
      })
      .reply(201, {
        requiredStringProperty: "radda radda",
        testMethod: "post",
        account_sid: "123",
        sid: 1,
      });

    return twilio.api.v2010
      .accounts("123")
      .calls.create({
        requiredStringProperty: "radda radda",
        testMethod: "post",
        account_sid: "123",
        sid: 1,
      })
      .then(() => scope.done());
  });

  it("builds a call instance from a modeled 307 response", async () => {
    const scope = nock("http://api.twilio.com")
      .get("/2010-04-01/Accounts/123/Calls/1.json")
      .reply(307, { account_sid: "123", sid: "CA1", test_string: "Ahoy" });

    const call = await twilio.api.v2010.accounts("123").calls(1).fetch();
    expect(call).toBeInstanceOf(CallInstance);
    expect(call.testString).toBe("Ahoy");
    scope.done();
  });

  it("keeps both the 307 model and HTTP metadata", async () => {
    const scope = nock("http://api.twilio.com")
      .get("/2010-04-01/Accounts/123/Calls/1.json")
      .reply(
        307,
        { account_sid: "123", sid: "CA1", test_string: "Ahoy" },
        { Location: "https://example.invalid/target" },
      );

    const response = await twilio.api.v2010
      .accounts("123")
      .calls(1)
      .fetchWithHttpInfo();
    expect(response.statusCode).toBe(307);
    expect(response.headers.location).toBe("https://example.invalid/target");
    expect(response.body).toBeInstanceOf(CallInstance);
    expect(response.body.testString).toBe("Ahoy");
    scope.done();
  });

  it("should remove a call", () => {
    const scope = nock("http://api.twilio.com")
      .delete("/2010-04-01/Accounts/123/Calls/1.json")
      .reply(204);

    return twilio.api.v2010
      .accounts("123")
      .calls(1)
      .remove()
      .then(() => scope.done());
  });

  it("should create a feedback summary", () => {
    const scope = nock("http://api.twilio.com")
      .post("/2010-04-01/Accounts/123/Calls/Feedback/Summary/456.json", {
        EndDate: "2022-08-01",
        StartDate: "2022-08-01",
        AccountSid: "other-account",
      })
      .reply(201, { test_array: [{ count: 4 }] });

    return twilio.api.v2010
      .accounts("123")
      .calls.feedbackCallSummary("456")
      .update({
        endDate: "2022-08-01",
        startDate: "2022-08-01",
        accountSid: "other-account",
      })
      .then(() => scope.done());
  });
});
