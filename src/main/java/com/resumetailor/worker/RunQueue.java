package com.resumetailor.worker;

/** Starts a run: SQS + worker Lambda on AWS, an in-process executor locally. */
public interface RunQueue {

    void send(RunMessage message);
}
