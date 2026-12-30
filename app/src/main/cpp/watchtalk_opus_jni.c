#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <opus.h>

#define MAX_ENCODER_FRAME_SAMPLES 1920
#define MAX_DECODER_FRAME_SAMPLES 5760
#define MAX_OPUS_PACKET_BYTES 1500

JNIEXPORT jlong JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_encoderCreate(
    JNIEnv *env,
    jclass clazz,
    jint sampleRate,
    jint bitRate
) {
    (void)env;
    (void)clazz;
    int err = OPUS_OK;
    OpusEncoder *enc = opus_encoder_create(sampleRate, 1, OPUS_APPLICATION_VOIP, &err);
    if (enc == NULL || err != OPUS_OK) {
        if (enc != NULL) opus_encoder_destroy(enc);
        return 0;
    }
    opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitRate));
    opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(5));
    opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    return (jlong)(intptr_t)enc;
}

JNIEXPORT jint JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_encoderEncode(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jbyteArray pcmS16Le,
    jint pcmOffset,
    jint frameSamples,
    jbyteArray outPacket
) {
    (void)clazz;
    if (handle == 0 || pcmS16Le == NULL || outPacket == NULL) {
        return OPUS_BAD_ARG;
    }
    if (frameSamples <= 0 || frameSamples > MAX_ENCODER_FRAME_SAMPLES || pcmOffset < 0) {
        return OPUS_BAD_ARG;
    }
    const jsize pcmByteLen = frameSamples * 2;
    const jsize srcLen = (*env)->GetArrayLength(env, pcmS16Le);
    if (pcmByteLen > srcLen || pcmOffset > srcLen - pcmByteLen) {
        return OPUS_BAD_ARG;
    }
    jsize outLen = (*env)->GetArrayLength(env, outPacket);
    if (outLen <= 0) {
        return OPUS_BUFFER_TOO_SMALL;
    }
    if (outLen > MAX_OPUS_PACKET_BYTES) {
        outLen = MAX_OPUS_PACKET_BYTES;
    }

    uint8_t raw[MAX_ENCODER_FRAME_SAMPLES * 2];
    opus_int16 pcm[MAX_ENCODER_FRAME_SAMPLES];
    unsigned char pkt[MAX_OPUS_PACKET_BYTES];

    (*env)->GetByteArrayRegion(env, pcmS16Le, pcmOffset, pcmByteLen, (jbyte *)raw);
    if ((*env)->ExceptionCheck(env)) {
        return OPUS_INTERNAL_ERROR;
    }

    for (jint i = 0; i < frameSamples; i++) {
        const uint16_t lo = (uint16_t)raw[i * 2];
        const uint16_t hi = (uint16_t)raw[i * 2 + 1] << 8;
        pcm[i] = (opus_int16)(hi | lo);
    }

    OpusEncoder *enc = (OpusEncoder *)(intptr_t)handle;
    const opus_int32 encodedBytes = opus_encode(enc, pcm, frameSamples, pkt, outLen);
    if (encodedBytes > 0) {
        (*env)->SetByteArrayRegion(env, outPacket, 0, encodedBytes, (const jbyte *)pkt);
        if ((*env)->ExceptionCheck(env)) {
            return OPUS_INTERNAL_ERROR;
        }
    }
    return encodedBytes;
}

JNIEXPORT void JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_encoderReset(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) return;
    OpusEncoder *enc = (OpusEncoder *)(intptr_t)handle;
    opus_encoder_ctl(enc, OPUS_RESET_STATE);
}

JNIEXPORT void JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_encoderDestroy(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) return;
    OpusEncoder *enc = (OpusEncoder *)(intptr_t)handle;
    opus_encoder_destroy(enc);
}

JNIEXPORT jlong JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_decoderCreate(
    JNIEnv *env,
    jclass clazz,
    jint sampleRate
) {
    (void)env;
    (void)clazz;
    int err = OPUS_OK;
    OpusDecoder *dec = opus_decoder_create(sampleRate, 1, &err);
    if (dec == NULL || err != OPUS_OK) {
        if (dec != NULL) opus_decoder_destroy(dec);
        return 0;
    }
    return (jlong)(intptr_t)dec;
}

JNIEXPORT jint JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_decoderDecode(
    JNIEnv *env,
    jclass clazz,
    jlong handle,
    jbyteArray packet,
    jint packetLen,
    jbyteArray outPcmS16Le,
    jint maxFrameSamples
) {
    (void)clazz;
    if (handle == 0 || packet == NULL || outPcmS16Le == NULL) {
        return OPUS_BAD_ARG;
    }
    if (packetLen <= 0 || packetLen > MAX_OPUS_PACKET_BYTES) {
        return OPUS_BAD_ARG;
    }
    const jsize arrLen = (*env)->GetArrayLength(env, packet);
    if (packetLen > arrLen) {
        return OPUS_BAD_ARG;
    }
    if (maxFrameSamples <= 0 || maxFrameSamples > MAX_DECODER_FRAME_SAMPLES) {
        return OPUS_BAD_ARG;
    }
    const jsize outLen = (*env)->GetArrayLength(env, outPcmS16Le);
    if (maxFrameSamples * 2 > outLen) {
        return OPUS_BUFFER_TOO_SMALL;
    }

    unsigned char pkt[MAX_OPUS_PACKET_BYTES];
    opus_int16 pcm[MAX_DECODER_FRAME_SAMPLES];
    uint8_t raw[MAX_DECODER_FRAME_SAMPLES * 2];

    (*env)->GetByteArrayRegion(env, packet, 0, packetLen, (jbyte *)pkt);
    if ((*env)->ExceptionCheck(env)) {
        return OPUS_INTERNAL_ERROR;
    }

    OpusDecoder *dec = (OpusDecoder *)(intptr_t)handle;
    const int decodedSamples = opus_decode(dec, pkt, packetLen, pcm, maxFrameSamples, 0);
    if (decodedSamples <= 0) {
        return decodedSamples;
    }

    for (int i = 0; i < decodedSamples; i++) {
        const uint16_t s = (uint16_t)pcm[i];
        raw[i * 2] = (uint8_t)(s & 0xFF);
        raw[i * 2 + 1] = (uint8_t)((s >> 8) & 0xFF);
    }

    (*env)->SetByteArrayRegion(env, outPcmS16Le, 0, decodedSamples * 2, (const jbyte *)raw);
    if ((*env)->ExceptionCheck(env)) {
        return OPUS_INTERNAL_ERROR;
    }
    return decodedSamples;
}

JNIEXPORT void JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_decoderReset(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) return;
    OpusDecoder *dec = (OpusDecoder *)(intptr_t)handle;
    opus_decoder_ctl(dec, OPUS_RESET_STATE);
}

JNIEXPORT void JNICALL
Java_com_watchtalk_wear_audio_NativeOpus_decoderDestroy(
    JNIEnv *env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) return;
    OpusDecoder *dec = (OpusDecoder *)(intptr_t)handle;
    opus_decoder_destroy(dec);
}
