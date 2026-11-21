#import "StarweaveFileSave.h"
@interface StarweaveFileSave ()
@property(nonatomic, copy) NSString *pendingCallback;
@property(nonatomic, strong) NSURL *temporaryDirectory;
@end
@implementation StarweaveFileSave
- (void)save:(CDVInvokedUrlCommand *)command {
    if (self.pendingCallback) {
        [self.commandDelegate sendPluginResult:[CDVPluginResult resultWithStatus:CDVCommandStatus_ERROR messageAsString:@"已有文件正在保存"] callbackId:command.callbackId]; return;
    }
    NSString *name = [command argumentAtIndex:0 withDefault:@"download"];
    NSString *encoded = [command argumentAtIndex:2 withDefault:@""];
    if (![name isKindOfClass:[NSString class]] || ![encoded isKindOfClass:[NSString class]] || encoded.length > 27962028) {
        [self.commandDelegate sendPluginResult:[CDVPluginResult resultWithStatus:CDVCommandStatus_ERROR messageAsString:@"文件数据无效或超过 20 MiB"] callbackId:command.callbackId]; return;
    }
    NSData *bytes = [[NSData alloc] initWithBase64EncodedString:encoded options:0];
    if (!bytes || bytes.length > 20 * 1024 * 1024) {
        [self.commandDelegate sendPluginResult:[CDVPluginResult resultWithStatus:CDVCommandStatus_ERROR messageAsString:@"文件数据无效或超过 20 MiB"] callbackId:command.callbackId]; return;
    }
    self.pendingCallback = command.callbackId;
    name = [[name componentsSeparatedByCharactersInSet:[NSCharacterSet characterSetWithCharactersInString:@"/\\:"]] componentsJoinedByString:@"_"];
    name = [[name componentsSeparatedByCharactersInSet:NSCharacterSet.controlCharacterSet] componentsJoinedByString:@"_"];
    if (!name.length || [name isEqualToString:@"."] || [name isEqualToString:@".."]) name = @"download";
    self.temporaryDirectory = [NSURL fileURLWithPath:[NSTemporaryDirectory() stringByAppendingPathComponent:NSUUID.UUID.UUIDString] isDirectory:YES];
    NSError *error = nil;
    [[NSFileManager defaultManager] createDirectoryAtURL:self.temporaryDirectory withIntermediateDirectories:YES attributes:nil error:&error];
    NSURL *file = [self.temporaryDirectory URLByAppendingPathComponent:name];
    if (error || ![bytes writeToURL:file options:NSDataWritingAtomic error:&error]) {
        [self finish:NO cancelled:NO]; return;
    }
    dispatch_async(dispatch_get_main_queue(), ^{
        UIDocumentPickerViewController *picker;
        if (@available(iOS 14.0, *)) picker = [[UIDocumentPickerViewController alloc] initForExportingURLs:@[file] asCopy:YES];
        else picker = [[UIDocumentPickerViewController alloc] initWithURL:file inMode:UIDocumentPickerModeExportToService];
        picker.delegate = self;
        picker.modalPresentationStyle = UIModalPresentationFormSheet;
        UIViewController *presenter = self.viewController;
        while (presenter.presentedViewController && !presenter.presentedViewController.isBeingDismissed) presenter = presenter.presentedViewController;
        [presenter presentViewController:picker animated:YES completion:nil];
    });
}
- (void)documentPicker:(UIDocumentPickerViewController *)controller didPickDocumentsAtURLs:(NSArray<NSURL *> *)urls { [self finish:YES cancelled:NO]; }
- (void)documentPickerWasCancelled:(UIDocumentPickerViewController *)controller { [self finish:YES cancelled:YES]; }
- (void)finish:(BOOL)success cancelled:(BOOL)cancelled {
    if (!self.pendingCallback) return;
    CDVPluginResult *result = success ? [CDVPluginResult resultWithStatus:CDVCommandStatus_OK messageAsDictionary:@{@"cancelled": @(cancelled)}] : [CDVPluginResult resultWithStatus:CDVCommandStatus_ERROR messageAsString:@"保存文件失败"];
    [self.commandDelegate sendPluginResult:result callbackId:self.pendingCallback];
    self.pendingCallback = nil;
    if (self.temporaryDirectory) [[NSFileManager defaultManager] removeItemAtURL:self.temporaryDirectory error:nil];
    self.temporaryDirectory = nil;
}
- (void)onReset { [self finish:NO cancelled:NO]; }
@end
