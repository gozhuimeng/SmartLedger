package com.javawork.SmartLedger.voice;

import java.util.List;
import java.util.Map;

import com.javawork.SmartLedger.vo.BillDraftResponse;
import com.javawork.SmartLedger.vo.BillResponse;

public interface VoiceTurnPort {

	void sendEvent(Map<String, Object> event);

	void sendPcm(byte[] pcm);

	List<BillDraftResponse> pendingBills();

	void onDraftUpdate(List<BillDraftResponse> pendingBills, List<BillResponse> savedBills);

	boolean isClientOpen();

}
