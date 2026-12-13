/**
 * Fake in-memory adapters of every port, to program and test the use cases without starting
 * MongoDB, Hazelcast or Consul. Each one passes the same contract test as the real adapter
 * ({@link es.ulpgc.bigdata.core.application.contract}). Published in core-application-tests.jar.
 */
package es.ulpgc.bigdata.core.application.fake;
