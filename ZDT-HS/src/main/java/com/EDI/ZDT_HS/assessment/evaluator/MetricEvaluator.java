package com.EDI.ZDT_HS.assessment.evaluator;

public interface MetricEvaluator {
    String metricId();
    Double evaluate(String versionId) throws Exception;
}
