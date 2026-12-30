"""Verify the exact reviewed changes against AndroidAPS 4.0.2-dev-a. Run in a clean checkout."""
import subprocess

BASE = 'b523744bbb261f23c55761bb9a66269760345308'
APEX7 = 'cb9c88a33ac34fcdc5e87cfb2f88cea515ed49b5'
DRIVER = 'pump/apex/src/main/kotlin/app/aaps/pump/apex/'
COMMANDS = DRIVER + 'connectivity/commands/'
# Exact read-side changes since Apex7: journal/statistics requests, slot count, response
# mapping and alarm codes. Command encoders for therapy and compatibility must still match Apex7.
APEX_READS = {
    COMMANDS+'device/GetValue.kt':'adabbb18126ddc8d13c61dc21af04a784a8f7e26',
    COMMANDS+'pump/PumpCommand.kt':'a0ce68c154c0e29f5f74e727715b7bc99cdfbbfb',
    COMMANDS+'pump/PumpObjects.kt':'279739f46f94fc53a185c55465a038dbbce9cb33',
    COMMANDS+'pump/StatusV1.kt':'cc595fb340758e2bcbec3a57b55a58d04772f15f',
}
APS = 'plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/'
TEST = 'plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/'
MED = 'pump/medtrum/src/'
API = 'core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/'
SMB = APS + 'openAPSSMB/DetermineBasalSMB.kt'
RECEIVER = 'app/src/main/kotlin/app/aaps/receivers/DataReceiver.kt'
CGM = 'plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/'
CGM_TESTS = 'plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/'
RECEIVER_TEST = 'app/src/test/kotlin/app/aaps/receivers/DataReceiverTest.kt'
CGM_TEST = 'database/impl/src/androidHostTest/kotlin/app/aaps/database/transactions/CgmSourceTransactionTest.kt'
# 4.0.2-dev-a contains the upstream changes previously backported to 4.0.1.
# An unlisted difference in any of the checked paths (including all of SafetyPlugin)
# is a failure, even if a file was in the old list.
REVIEWED = {
    # Reject malformed mode requests and invalid autosens inputs. Keep the two window boundaries distinct.
    APS+'loop/LoopPlugin.kt':'db44661114cdaf34039880aaf2a544cf4e6860d8',
    TEST+'loop/LoopPluginTest.kt':'e428de238ddfe2491328b8931ab5dfc2b3e29daf',
    'plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/AbstractSensitivityPlugin.kt':'e0ddd3d007a6a7732c893726f120905e9af31cd3',
    'plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityWeightedAveragePlugin.kt':'fca2d7ab1f9c207f61afd72e8560673d747597ec',
    'plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityAAPSPlugin.kt':'b4734249fc45d0811596fc0e60f68da0d0e44b58',
    'plugins/sensitivity/src/androidHostTest/kotlin/app/aaps/plugins/sensitivity/SensitivityTestBase.kt':'3ec21a3c7962a11c6a77fabfacc90895b1ddbfd6',
    'plugins/sensitivity/src/androidHostTest/kotlin/app/aaps/plugins/sensitivity/SensitivityWeightedAveragePluginTest.kt':'ba456be4a4213dd550629c92d099cbc34ba8841e',
    'plugins/sensitivity/src/androidHostTest/kotlin/app/aaps/plugins/sensitivity/SensitivityAAPSPluginTest.kt':'271a433acf3cd10d6ec7fe873d1e25be5644d0af',
    # Reject invalid Autotune input or an undefined result, preserve weekday selection and check import recovery.
    TEST+'autotune/AutotuneCoreTest.kt':'ee26714aee50a3ecb413c484ccf8a95d22eebb00',
    TEST+'autotune/AutotuneCoreZoneTest.kt':'981e7104a0868a0ca272eed0660d0d904acf4a19',
    TEST+'autotune/compose/AutotuneScreenTest.kt':'e8ac75a2cea0c655e5f9411c14f7df6e43472698',
    TEST+'autotune/compose/AutotuneViewModelTest.kt':'8ddf53b98acb84f19f6ab2e1ddc96961b4ec5fbb',
    TEST+'loop/runningMode/RunningModeReconcilerTest.kt':'748e4f727fd3eac92b08e1eeaa7ac82fcbd8eada',
    APS+'autotune/AutotuneCore.kt':'addc72f68772bba856e7637e4a5ceb87951d6bc5',
    APS+'autotune/compose/AutotuneScreen.kt':'064c63d4b2fb55f3f6aa9a21480c10faffad854f',
    APS+'autotune/compose/AutotuneViewModel.kt':'aa2a983242101bc5db4541b943d057e9620724f9',
    # Lifecycle-only Medtrum view models, no change to patch steps, commands or pump state.
    MED+'main/kotlin/app/aaps/pump/medtrum/compose/MedtrumOverviewViewModel.kt':'e62fcf099502b87f8a2737bc8952cb6d80ac6263',
    MED+'main/kotlin/app/aaps/pump/medtrum/compose/MedtrumPatchViewModel.kt':'006c76ec65e94dc6d7bd913f66531fd4464d5d08',
    MED+'test/kotlin/app/aaps/pump/medtrum/compose/MedtrumOverviewViewModelTest.kt':'52269fc030732aa7749632902135c2782f437e5b',
    # Retire old exchanges and block ambiguous delivery replays. Original pump operations checked below.
    MED+'main/res/values/strings.xml':'fd82872270c488d5feba35cae8179bccb495cf86',
    MED+'test/kotlin/app/aaps/pump/medtrum/services/MedtrumExchangeTest.kt':'22d09a218e4fd032c7b0f93ac3173d8fe3c54111',
    # Review the Oref1 input range once and compare bounded medians for observation only.
    API+'AutosensResult.kt':'fc8a9ab1c021359db5470bda1d29760dc895cc64',
    'plugins/sensitivity/src/androidHostTest/kotlin/app/aaps/plugins/sensitivity/SensitivityOref1PluginTest.kt':'b8d6cbfe6390c36d4d43b9117254542e7bd0af77',
    'plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityOref1Plugin.kt':'6f987beb3232377ef8a050794c9f1d1dbb1ca349',
    # Expose actual COB timestamps for observation without altering calculations.
    API+'MealData.kt':'568e8d19c0a464e78842586f6ece025aa2bcf79a',
    # Notification definitions and deduplication after successful local storage.
    CGM_TESTS+'NotificationReaderPluginTest.kt':'7559daeeeb497058850881ab93fa72115585f040',
    CGM_TESTS+'notificationreader/GlucoseDeduplicatorTest.kt':'8916120ebbe50e439a25c5cfad81ba1850c68c86',
    CGM_TESTS+'notificationreader/NotificationCollectorServiceTest.kt':'2ca443cb5c6b4848b2a63d8e2d1faab0aa565a35',
    CGM+'NotificationReaderPlugin.kt':'38d4ecd6dca8be714bbcc30a4bed09d72b4f234e',
    CGM+'notificationreader/GlucoseDeduplicator.kt':'1a18dc6f318fc5734a3656a4afa86aa87b66a0f4',
    CGM+'notificationreader/NotificationCollectorService.kt':'3269d032a65874acb54420b6c526efb09af1895f',
    # Reject invalid pump step sizes before microbolus calculations.
    TEST+'openAPSSMB/OpenAPSSMBPluginTest.kt':'6a8bc5617ff731da32b7936be805dc3299c887f7',
    APS+'PumpInput.kt':'16cf1c57ee76a7154c7388180f7ed7263e6d34b4',
    # Pump connection lifecycle, confirmed descriptors and calculation progress ownership.
    'workflow/src/commonMain/kotlin/app/aaps/workflow/PostCalculationRunner.kt':'12230ad0bf84ccd57d2682f78f9090a3fe5d3710',
    # Atomic publication, read-only client refresh and rechecks on the master.
    API+'APS.kt':'7894921c6f8aa72296394cb7538fde1edd31c68c',
    TEST+'compose/OpenAPSComposeContentTest.kt':'737372403859ddd8fa6e5b253b48e6be395755be',
    TEST+'compose/OpenAPSViewModelTest.kt':'aea36ef81f5520e32007beb8a5bdd41c86b4f485',
    APS+'compose/OpenAPSComposeContent.kt':'7c81890aa6d6107cf6e58f9e061eb42d5c7ded83',
    APS+'compose/OpenAPSViewModel.kt':'4bfbdea3619fd494fa945dfd4fe9aa737165c23c',
    APS+'openAPSAMA/OpenAPSAMAPlugin.kt':'c4a20c1db6284131ba5c5d2e5fd924d588643508',
    APS+'openAPSSMB/OpenAPSSMBPlugin.kt':'14d4ef76516f50de54f3921339b53fb6a33ba82e',
    # Diagnostic-only additions to the official SMB implementation and transient RT metadata.
    API+'RT.kt':'3510bf1482ff988908b1ebf6a3f57735118dc84c',
    API+'SmbObservation.kt':'3ad2a05543cd3bccaaad4625c23bb59cbf396c58',
    TEST+'openAPSSMB/DetermineBasalSMBTest.kt':'84e44fb909011b2e45178697ab0f7fd2b18c032c',
    SMB:'a19d0028d4a86ecdf12cc7c9b8e5f61171ac7894',
    # AutoISF remains opt-in, as in the 24 December community build.
    TEST+'openAPSAutoISF/OpenAPSAutoISFPluginTest.kt':'3dda6026be8e2c7db838cc54ba18693aab079615',
    APS+'openAPSAutoISF/OpenAPSAutoISFPlugin.kt':'2f72f18353bcea0c9b0c8cc2760d6c4605d471d6',
    # Bounded network retries, autotune lifecycle, graph diagnostics and validated inputs.
    'plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/autotune/AutotunePluginTest.kt':'710dc678908dccc3d34d2ecea1310f769accb971',
    'plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/autotune/AutotunePlugin.kt':'33c9ea34922d88a93391a119f93661663cdaf0ee',
    'plugins/constraints/src/androidHostTest/kotlin/app/aaps/plugins/constraints/signatureVerifier/SignatureVerifierPluginTest.kt':'4d5e9526f9ddbefdc5f2dcf6d5999a04fb1725f8',
    'plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/signatureVerifier/SignatureVerifierPlugin.kt':'e5e4d3b06f2a0c10faf9d3f237557e976718f6fc',
    'workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt':'fb50f172755ed949d2660679f28539d46085078e',
    'plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/signatureVerifier/CertificateRefreshAttempts.kt':'15bd59227c8f5a5b52cea9fd320d889bf893e1fd',
    # Validate all deviation inputs and the existing double-reading rule; keep filters isolated.
    'plugins/calibration/src/androidHostTest/kotlin/app/aaps/plugins/calibration/LinearCalibrationPluginTest.kt':'a4fd51339323f3831e4dcd3e74d0163dbc162552',
    'plugins/calibration/src/commonMain/kotlin/app/aaps/plugins/calibration/LinearCalibrationPlugin.kt':'788f40ea012a4804557cd9051bac3805a8daf7d4',
    'plugins/constraints/src/androidHostTest/kotlin/app/aaps/plugins/constraints/bgQualityCheck/BgQualityCheckPluginTest.kt':'6ae0f3c61ba430094ed5187a5b28d0b689ae68ab',
    'plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/bgQualityCheck/BgQualityCheckPlugin.kt':'47e33e303d4e06f4a1e3b510effa44b62b75f771',
    'plugins/smoothing/src/androidHostTest/kotlin/app/aaps/plugins/smoothing/UnscentedKalmanFilterPluginTest.kt':'9b4fab5e61772759cd84f1c63962e810ef35dcef',
    'plugins/smoothing/src/commonMain/kotlin/app/aaps/plugins/smoothing/UnscentedKalmanFilterPlugin.kt':'c7a78e581e6eced405df789efc7878c0f2149d1a',
    'workflow/src/androidHostTest/kotlin/app/aaps/workflow/PrepareGraphDataRunnerTest.kt':'fac97e3a9da277223882f45075b35a488a8475aa',
    'workflow/src/commonMain/kotlin/app/aaps/workflow/DeviationInputs.kt':'8445c5c53ce753a55f7d452cbdfc2b13b9388783',
    # Serialized manual reset and tests of the executor barrier.
    'workflow/src/commonMain/kotlin/app/aaps/workflow/CalculationExecutor.kt':'61f4f3bb94626033671064e671e9d614664a86a6',
    'workflow/src/commonMain/kotlin/app/aaps/workflow/CalculationWorkflowImpl.kt':'c1d0a1406aea66325cc9053862c66ddc2ecccf40',
    'workflow/src/commonMain/kotlin/app/aaps/workflow/CoroutineCalculationExecutor.kt':'f4ecfc71d258f66b18842aeab7d51ee1af571795',
    'workflow/src/commonMain/kotlin/app/aaps/workflow/LazyCalculationExecutor.kt':'da45ed62295dc5bac6f08c8ff0b02032ba74a557',
    'workflow/src/commonTest/kotlin/app/aaps/workflow/CoroutineCalculationExecutorTest.kt':'de2fb38f5aeb7cfe878b31e51cbe570b101d7971',
    'workflow/src/androidHostTest/kotlin/app/aaps/workflow/DatabaseResetTest.kt':'d675f51d2f898dcb78fcdf97635b2d4d82dfe84f',
    # CGM timing and history, parser checks, BLE resources.
    'plugins/source/src/androidHostTest/kotlin/app/aaps/plugins/source/LumiHistoryBufferTest.kt':'ccb5d66ba09cdc60b47bd0a2f17edad913ffc5d9',
    'plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/LumiHistoryBuffer.kt':'65ed2cb8c4b5ede48847cb3b6639769ca21896d4',
    RECEIVER:'99bc8682c2918c8a72f6a8af5d98a256bcc364c2',
    RECEIVER_TEST:'94ac4981bed035584440a4aac253a6c6627c38e9',
    CGM_TEST:'61a8684adcbefbeec9ffe9ccc9dc1562fc48d161',
    CGM_TESTS+'AidexWorkerTest.kt':'37fa99ea805a77219322c7bc40c2288687d06658',
    CGM_TESTS+'DexcomPluginTest.kt':'a235025158d943d4df7e5ef4a36461afcb5643f1',
    CGM_TESTS+'PatchedSiAppWorkerTest.kt':'4df40ba00fd00ad66f8e8a56c7dd891e9b5ea88a',
    CGM+'AidexPlugin.kt':'42bac8acd8ddafb9988a53e083367b3988ed05b5',
    CGM+'PatchedSiAppPlugin.kt':'8b227df25f610200d740b3a91370b12f634fc104',
    'plugins/source/src/androidMain/res/values-ru-rRU/apex9_aidex_ble.xml':'2f1087ad34777c1955d8c66a22cdaa52d10280bc',
    'plugins/source/src/androidMain/res/values/apex9_aidex_ble.xml':'789b6b1c4156aab535be46601ae70b6de79fe164',
    # Medtrum monotonic disconnect and BLE lifecycle. Original delivery commands retained.
    MED+'main/kotlin/app/aaps/pump/medtrum/MedtrumPump.kt':'1cded2ae3898715016b20fc3d9f91f8d725ce9a9',
    MED+'main/kotlin/app/aaps/pump/medtrum/ble/MedtrumBleTransportImpl.kt':'8cd5c69a8a7dcc2a65c81a99e722c677480ff21b',
    MED+'main/kotlin/app/aaps/pump/medtrum/services/MedtrumService.kt':'05ace864c414311499700cc724ff5e89d8991a9c',
    MED+'main/res/values-ru-rRU/strings.xml':'683af163d567ca3e549119a3e82a9b435949235e',
    MED+'test/kotlin/app/aaps/pump/medtrum/MedtrumPumpTest.kt':'34aeec7a8a47f44016b1d3549f7c36450728f1e8',
    MED+'test/kotlin/app/aaps/pump/medtrum/ble/MedtrumBleTransportContractTest.kt':'a6faa68db05bb21edecc797c3ff1b3ca987fc420',
}

# The same post-meal observer as before the upgrade. Pin the version declaration as well.
IDENTITY_AND_OBSERVER = {
    # Rejected sensitivity must not reach automation or display, and must not hide current COB.
    'plugins/main/src/androidHostTest/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPluginCacheTest.kt':'17625c9ea7916dc55a725d22ac9d01db94d09827',
    'core/interfaces/src/commonTest/kotlin/app/aaps/core/interfaces/aps/AutosensResultTest.kt':'c1c14589eba8588fedd422e68135caabbbc59b92',
    'plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/triggers/TriggerAutosensValue.kt':'914c76544a24519217d9ac95e0f186d871e76a2e',
    'plugins/automation/src/androidHostTest/kotlin/app/aaps/plugins/automation/triggers/TriggerAutosensValueTest.kt':'0b8f561e61ec260193fcecc1fe01e837dc16d438',
    'implementation/src/commonMain/kotlin/app/aaps/implementation/overview/SensitivityOverviewImpl.kt':'e1dceebc1717c8cfa392ee1cc1cfeba61a9e0570',
    'implementation/src/androidHostTest/kotlin/app/aaps/implementation/overview/SensitivityOverviewImplTest.kt':'f53cffa72cb7aa38820e3f973f294f017fee89ed',
    # Check notification lifecycle and independent phone and watch dispatch.
    'implementation/src/androidMain/kotlin/app/aaps/implementation/androidNotification/AlarmNotificationManager.kt':'6390161360f538971bbdfc82ef138aeafe7ccb05',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/notifications/AndroidSystemNotificationPlatform.kt':'bb143053b4ade818ca6511964c38a3d9ce186503',
    # Invalidate stale effective profile wrappers after an algorithm or database revision change.
    'implementation/src/commonMain/kotlin/app/aaps/implementation/profile/ProfileFunctionImpl.kt':'61e1b1d440be76f81c0e20e96a5dd83e2b7ebfa7',
    # Expose actual COB timestamps for observation without altering calculations.
    'core/interfaces/src/androidMain/kotlin/app/aaps/core/interfaces/telemetry/ApsTelemetryFields.kt':'50c0433bbd8c475aefbaa78022fee719b0db5e3e',
    # Notification definitions and deduplication after successful local storage.
    'core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/OverviewMarks.kt':'1a926d137ff67a7b2cd44526461a9d5e89fe5f20',
    'implementation/src/commonMain/kotlin/app/aaps/implementation/maintenance/PreferenceImportApplier.kt':'f23c92569f2f83ed2066946173fe12f4848de6d1',
    'implementation/src/commonMain/kotlin/app/aaps/implementation/sharedPreferences/PreferencesImpl.kt':'b1d72e58679faeb89e7aa527c8f2827cbfdcd756',
    # Reject invalid pump step sizes before microbolus calculations.
    'ui/src/commonMain/kotlin/app/aaps/ui/compose/insulinManagement/InsulinManagementViewModel.kt':'d4b84c659331dca77563e50bd50be6d89ae5e2bd',
    'ui/src/commonMain/kotlin/app/aaps/ui/compose/tempTarget/TempTargetManagementViewModel.kt':'d5190055bf03e91423939c3653d54540e857a501',
    # Pump connection lifecycle, confirmed descriptors and calculation progress ownership.
    'implementation/src/commonMain/kotlin/app/aaps/implementation/notifications/CommonNotificationManager.kt':'2cef9fdeba8d39d41dd9288214c124ea61121c85',
    # Atomic publication, read-only client refresh and rechecks on the master.
    'implementation/src/commonMain/kotlin/app/aaps/implementation/bolus/MasterActionExecutorImpl.kt':'343ac04654d3979dae62244b8ebfd2efd0ddc00a',
    'implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandExecutor.kt':'39bf40a66bcdc37e6aeb7534516e921e53dc6d96',
    'plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt':'8c498f6f29afbc9069b45d138170a3d21954b36b',
    'plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt':'d837b7542b646847c3f7ac16eb16fd52a6279890',
    'database/impl/src/commonMain/kotlin/app/aaps/database/transactions/CgmSourceTransaction.kt':'201d8f0ceb87b26f642cfc3c8609913fe58a0f51',
    'database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/PersistenceLayerImpl.kt':'d90c54b568c2373623dd749803f60cfe25dcf739',
    'app/src/main/kotlin/app/aaps/LumiMinuteObservation.kt':'e358666f344c21137ca144fbdb41d40e1c41c4ab',
    'core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/PersistenceLayer.kt':'34f69a7b797aa60f8639d04ccb949409a0018c1b',
    'core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/rx/events/EventAutosensCalculationFinished.kt':'0dba01de60803446cc7eba720c95933988330684',
    'app/src/main/kotlin/app/aaps/MainApp.kt':'114b650c7416f2ccbefe3a595cadf3192da7a5eb',
    'app/src/testFull/kotlin/app/aaps/LumiMinuteObservationTest.kt':'9157ed2a01d3f6afce501a88aeb7e13c7556d324',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/telemetry/ReviewTables.kt':'7579afc2f0c04e6c05bbf6b161aec87b1e4661e1',
    'buildSrc/src/main/kotlin/Versions.kt':'135bccc4099880184db22ae5f1b01f76116c9f61',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/telemetry/ForecastAudit.kt':'58b4f860002e1ed5e20ed2abb60f8a0f3cd0bd34',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/telemetry/PostMealShadow.kt':'c21f0bd3e666bf6a429258ab7b38b2ec0e4617a7',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/telemetry/TherapyTelemetryCollector.kt':'a4986fed7aba5e8c28d4fe0e019ab78bc1280443',
    'implementation/src/androidMain/kotlin/app/aaps/implementation/telemetry/TherapyTelemetryStore.kt':'1ecc500c145d395b0aff35c0bc89d35ebf83802a',
}
def git(*args):
    return subprocess.check_output(['git',*args]).decode('utf-8','surrogateescape')
def check():
    git('merge-base','--is-ancestor',BASE,'HEAD')
    # Transport, confirmation ownership and retry behaviour are reviewed independently.
    # Keep upstream's entire delivery, cancellation, reconciliation and expiry section.
    service = MED + 'main/kotlin/app/aaps/pump/medtrum/services/MedtrumService.kt'
    def medtrum_operations(ref):
        body = git('show',ref+':'+service)
        start = body.index('    fun startPrime(')
        return body[start:body.index('    override fun onConnected()',start)]
    if medtrum_operations('HEAD') != medtrum_operations(BASE):
        raise SystemExit('Medtrum operations changed outside transport and confirmation handling')
    changed=set(git('diff','--name-only','--no-renames',APEX7,'HEAD','--',
                    COMMANDS,DRIVER+'ApexCompatibility.kt').splitlines())
    if changed!=set(APEX_READS):
        raise SystemExit('Unexpected Apex7 command changes '+str(changed^set(APEX_READS)))
    # Kotlin 2.5 requires an explicit Unit on the history failure callback.
    # Includes the V4 observer and read-only CSV snapshot, alarm replacement, urgent audio and tests.
    if git('rev-parse','HEAD:pump/apex/src').strip()!='8b707de0a8bc38b3a3fa34bd302216781818f3ae':
        raise SystemExit('Apex source or tests differ from the reviewed local driver')
    # SiBionics follows the upstream removal of the shared Nightscout upload switch.
    # Pin the complete native driver trees, original client library, tests and notices.
    drivers={
        'plugins/source/sibionics':'0ad9473fd2bd4401511d0d7dde60474b260e80d0',
        CGM+'aidexble':'020bfbfb6572a1b605771bca6f915e7d8533577d',
        CGM_TESTS+'aidexble':'5141f734c2f5d56ba6a64748e8fbec69f127b10d',
        'plugins/source/src/androidMain/kotlin/tk/glucodata/drivers/aidex/native':'100adc2c06dc6548e03ba99497a06e2a317a47bc',
        'plugins/source/third-party/aidex':'bb0f9e0cac81ef0d9c07ab5f68eaeaeb0c6257df',
    }
    for path,tree in drivers.items():
        if git('rev-parse','HEAD:'+path).strip()!=tree:
            raise SystemExit('Unexpected driver tree '+path)
    actual=set(git('diff','--name-only','--no-renames',BASE,'HEAD','--',
                   'plugins/aps','plugins/constraints','plugins/sensitivity','plugins/smoothing','plugins/calibration',
                   'plugins/source','pump/medtrum','workflow',API,RECEIVER,RECEIVER_TEST,CGM_TEST,
                   'implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt',
                   'ui/src/commonMain/kotlin/app/aaps/ui/compose/extendedBolusDialog/ExtendedBolusDialogViewModel.kt',
                   'app/src/main/kotlin/app/aaps/implementations/ConfigImpl.kt').splitlines())
    expected=set(REVIEWED) | set(git('ls-tree','-r','--name-only','HEAD',*drivers).splitlines())
    if actual!=expected:raise SystemExit('Unexpected path changes '+str(actual^expected))
    for path,blob in {**REVIEWED, **APEX_READS, **IDENTITY_AND_OBSERVER}.items():
        entry=git('ls-tree','HEAD',path).strip()
        if entry!='100644 blob '+blob+'\t'+path:raise SystemExit('Unreviewed source '+path)
    # Keep both autosens paths aligned with upstream. Apart from lazy debug messages, the
    # differences are input checks, diagnostics and suppressing invalid values on the graph.
    graph = 'workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt'
    def graph_body(rev):
        return [s for s in git('show',rev+':'+graph).splitlines()
                if not ('aapsLogger.debug(LTag.AUTOSENS)' in s and
                        ('">>>>> ' in s or '"No reference data for the latest bucket"' in s))]
    expected_graph = '\n'.join(graph_body(BASE))
    prediction = expected_graph[expected_graph.index('        val isTempTarget = ', expected_graph.index('        val lastAutosensResult = ')):
                                expected_graph.index('\n\n        // Only time and value:', expected_graph.index('        val lastAutosensResult = '))]
    if not prediction.startswith('        val isTempTarget = persistenceLayer.getTemporaryTargetActiveAt(') or len(prediction.splitlines()) != 6:
        raise SystemExit('Recheck upstream IOB prediction block')
    edits = [
        ('                ratioListCompose.add(GraphDataPoint(time, 100.0 * (autosensData.autosensResult.ratio - 1)))',
         '                val sensitivity = autosensData.autosensResult\n'
         '                if (!sensitivity.invalidInput) ratioListCompose.add(GraphDataPoint(time, 100.0 * (sensitivity.ratio - 1)))', 1),
        (prediction, '        if (!lastAutosensResult.invalidInput) {\n' +
         '\n'.join('    ' + line for line in prediction.splitlines()) + '\n        }', 1),
        ('        var slopeFromMaxDeviation = 0.0',
         '        if (hourAgoIndex !in 0 until table.size() || !avgDeviation.isFinite()) return DeviationSlopes()\n'
         '        var slopeFromMaxDeviation = 0.0', 1),
        ('            val ad = table.valueAt(index)',
         '            val ad = table.valueAt(index)\n'
         '            if (ad.time <= bgTime - T.hours(1).msecs() || ad.time >= bgTime || !ad.avgDeviation.isFinite()) continue', 1),
        ('            if (ad.avgDeviation > maxDeviation) {',
         '            if (!deviationSlope.isFinite()) continue\n'
         '            if (ad.avgDeviation > maxDeviation) {', 1),
        ('if (bg < 39 || bucketedData[i + 3].recalculated < 39) {',
         'if (!validDeviationInputs(bg, bucketedData[i + 1].recalculated, bucketedData[i + 3].recalculated)) {', 2),
        ('aapsLogger.error("! value < 39")', 'aapsLogger.error("Invalid glucose input for deviation")', 2),
    ]
    # Read-only cache counters, forwarded with the existing completion event.
    edits.extend([
        ('            val autosensDataTable = ads.autosensDataTable', '            val autosensDataTable = ads.autosensDataTable\n            var cacheHits = 0\n            var cacheMisses = 0', 2),
        ('                    previous = existing', '                    cacheHits++\n                    previous = existing', 2),
        ('                val profile = profileFunction.getProfile(bgTime)', '                cacheMisses++\n                val profile = profileFunction.getProfile(bgTime)', 2),
        ('            publishAds(data, ads, superseded)', '            publishAds(data, ads, superseded, cacheHits, cacheMisses, start)', 2),
        ('    private fun publishAds(data: PrepareGraphData, ads: AutosensDataStore, superseded: () -> Boolean) {\n        if (superseded())', '    private fun publishAds(data: PrepareGraphData, ads: AutosensDataStore, superseded: () -> Boolean,\n                           hits: Int, misses: Int, startedAt: Long) {\n        val replaced = superseded()\n        if (replaced)', 1),
        ('        else data.iobCobCalculator.ads = ads\n        // On the app scope', '        else data.iobCobCalculator.ads = ads\n        val metrics = if (!replaced && data.liveWindow) EventAutosensCalculationFinished.Cache(\n            hits, misses, (dateUtil.now() - startedAt).coerceAtLeast(0L), ads.lastBg()?.timestamp\n        ) else null\n        // On the app scope', 1),
        ('            rxBus.send(EventAutosensCalculationFinished(data.triggeredByNewBG))', '            rxBus.send(EventAutosensCalculationFinished(data.triggeredByNewBG, metrics))', 1),
    ])
    for original, replacement, count in edits:
        if expected_graph.count(original) != count:
            raise SystemExit('Recheck upstream input validation: ' + original)
        expected_graph = expected_graph.replace(original, replacement)
    if expected_graph.splitlines()!=graph_body('HEAD'):
        raise SystemExit('Graph changes outside the reviewed input checks and diagnostics')
    # The local trust decision and parsing must remain identical to the official source.
    verifier = 'plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/signatureVerifier/SignatureVerifierPlugin.kt'
    def verified_parts(rev):
        code=git('show',rev+':'+verifier)
        decision=code.split('override fun isLoopInvocationAllowed',1)[1].split('if (shouldDownloadCerts()',1)[0].strip()
        return decision,code.split('private fun showNotification()',1)[1]
    if verified_parts(BASE)!=verified_parts('HEAD'):
        raise SystemExit('Unexpected change in local signature enforcement or parsing')
    before=git('show',BASE+':'+SMB).splitlines(keepends=True)
    after=git('show','HEAD:'+SMB).splitlines(keepends=True)
    observed=[l for l in after if l.strip().startswith(('import app.aaps.core.interfaces.aps.SmbObservation','rT.smbObservation = '))]
    if len(observed)!=8 or [l for l in after if l not in observed]!=before:
        raise SystemExit('SMB calculation differs from the official source outside the reviewed observer')
    print('Apex9: reviewed blobs, unchanged original SMB expressions and control flow, configuration and safety guards checked.')
if __name__=='__main__':check()
