-- Accepted L2-port REQ -> both accepted CompData beats, not DCache latency.
-- :start_stamp = 0 for the raw distribution, or first resources.ready stamp.
-- Bound TxnID reuse by the next accepted request of the same requester/key.
WITH req AS (
  SELECT id, stamp AS start_stamp, message_srcID AS requester,
         message_txnID AS txn, message_opcode AS opcode,
         message_size AS size, message_expCompData AS exp_data,
         LEAD(stamp) OVER (
           PARTITION BY message_srcID, message_txnID ORDER BY stamp, id
         ) AS next_request
  FROM CchiReq WHERE accepted = 1
)
SELECT q.id, q.requester, q.txn, q.opcode, q.start_stamp,
       d.id AS dat_id, d.stamp AS data_stamp, d.message_dataID AS beat,
       d.message_respErr AS error
FROM req q LEFT JOIN CchiTxDat d
  ON d.accepted = 1 AND d.message_opcode = 0
  AND d.message_tgtID = q.requester AND d.message_txnID = q.txn
  AND d.stamp >= q.start_stamp
  AND (q.next_request IS NULL OR d.stamp < q.next_request)
WHERE q.opcode IN (3, 4, 16) AND q.size = 6 AND q.exp_data = 1
  AND q.start_stamp >= :start_stamp
ORDER BY q.id, d.stamp, d.id;
