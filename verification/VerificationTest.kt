package io.github.alexpmr.sdrandroid

import org.junit.Test

/** Executa no Gradle as suítes de verification/, que também rodam sozinhas pela linha de comando. */
class VerificationTest {
    @Test fun receiver() = run("ReceiverVerificationKt", "--extended")
    @Test fun sstv() = run("SstvVerificationKt")
    @Test fun usbDriver() = run("UsbDriverVerificationKt")
    @Test fun tuner() = run("TunerVerificationKt")
    @Test fun tools() = run("ToolsVerificationKt")
    @Test fun modes() = run("ModeVerificationKt")
    @Test fun audio() = run("AudioVerificationKt")

    private fun run(suite: String, vararg args: String) {
        Class.forName("io.github.alexpmr.sdrandroid.$suite")
            .getMethod("main", Array<String>::class.java)
            .invoke(null, args)
    }
}
