#import <Cordova/CDVPlugin.h>
#import <UIKit/UIKit.h>
@interface StarweaveFileSave : CDVPlugin <UIDocumentPickerDelegate>
- (void)save:(CDVInvokedUrlCommand *)command;
@end
