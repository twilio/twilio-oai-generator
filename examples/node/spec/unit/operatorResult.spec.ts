import Response from "../../lib/http/response";
import IntelligenceBase from "../../lib/rest/IntelligenceBase";
import Twilio from "../../lib/rest/Twilio";
import {
  ClassificationResultResult,
  ExtractionResultResult,
  OperatorResultPage,
  TextResultResult,
} from "../../lib/rest/intelligence/v3/operatorResult";

describe("Intelligence operator results", () => {
  const version = new IntelligenceBase(
    new Twilio("AC" + "0".repeat(32), "unused")
  ).v3;

  // Use the wire format to exercise the same constructor as fetch and list.
  function readPage(rows: [string, unknown][]) {
    const body = {
      meta: { key: "operator_results" },
      operator_results: rows.map(([output_format, result], index) => ({
        operator_result_id: String(index),
        output_format,
        result,
      })),
    };
    const response = new Response(200, JSON.stringify(body), {});
    return new OperatorResultPage(version, response, "/OperatorResults", {}, {})
      .instances;
  }

  it("hydrates the model selected by the discriminator on a mixed page", () => {
    const [text, classification, extraction] = readPage([
      ["TEXT", { text: "東京" }],
      ["CLASSIFICATION", { label: "POSITIVE" }],
      ["EXTRACTION", { entities: [{ name: "city", value: "Lima" }] }],
    ]);
    expect(text.result).toBeInstanceOf(TextResultResult);
    expect(text.result.text).toBe("東京");
    expect(classification.result).toBeInstanceOf(ClassificationResultResult);
    expect(classification.result.label).toBe("POSITIVE");
    expect(extraction.result).toBeInstanceOf(ExtractionResultResult);
    expect(extraction.result.entities).toEqual([
      { name: "city", value: "Lima" },
    ]);
  });

  it.each(["JSON", "FUTURE"])(
    "passes through %s even when keys overlap",
    (format) => {
      const result = {
        entities: [],
        text: false,
        label: 0,
        nested: [null, { score: 0 }],
      };
      const [row] = readPage([[format, result]]);
      expect(row.result).toStrictEqual(result);
      expect(row.toJSON().result).toStrictEqual(result);
      expect(JSON.parse(JSON.stringify(row)).result).toStrictEqual(result);
    }
  );

  it("preserves null and missing values without constructing a model", () => {
    const [empty, missing] = readPage([
      ["TEXT", null],
      ["EXTRACTION", undefined],
    ]);
    expect(empty.result).toBeNull();
    expect(missing.result).toBeUndefined();
  });
});
