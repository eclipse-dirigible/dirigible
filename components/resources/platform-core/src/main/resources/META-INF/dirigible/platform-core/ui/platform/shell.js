/*
 * Copyright (c) 2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
if (window !== top) {
  angular.module("platformShell", []).run(() => {
    document.body.innerHTML = "";
    document.body.innerText = "Shell cannot be loaded in an iframe!";
    console.error("Shell cannot be loaded in an iframe!");
  });
} else
  angular
    .module("platformShell", [
      "ngCookies",
      "platformUser",
      "platformTenant",
      "platformExtensions",
      "platformDialogs",
      "platformContextMenu",
      "platformLocale",
    ])
    .config(($locationProvider) => {
      $locationProvider.html5Mode({ enabled: true, requireBase: false });
    })
    .value("shellState", {
      perspectiveInternal: {
        id: "",
        label: "",
      },
      perspectiveListeners: [],
      set perspective(newData) {
        this.perspectiveInternal = newData;
        for (let l = 0; l < this.perspectiveListeners.length; l++) {
          this.perspectiveListeners[l](newData);
        }
      },
      get perspective() {
        return this.perspectiveInternal;
      },
      registerStateListener: function (listener) {
        this.perspectiveListeners.push(listener);
      },
    })
    .value("notifications", {
      notificationListInternal: [],
      notificationListListeners: [],
      add(notification) {
        this.notificationListInternal.unshift(notification);
        for (let l = 0; l < this.notificationListListeners.length; l++) {
          this.notificationListListeners[l](notification);
        }
      },
      set list(newData) {
        this.notificationListInternal = newData;
        for (let l = 0; l < this.notificationListListeners.length; l++) {
          this.notificationListListeners[l](newData);
        }
      },
      get list() {
        return this.notificationListInternal;
      },
      registerStateListener: function (listener) {
        this.notificationListListeners.push(listener);
      },
    })
    .constant("MessageHub", new MessageHubApi())
    .constant("Shell", new ShellHub())
    .config(function config($compileProvider) {
      $compileProvider.debugInfoEnabled(false);
      $compileProvider.commentDirectivesEnabled(false);
      $compileProvider.cssClassDirectivesEnabled(false);
    })
    .directive(
      "shellHeader",
      (
        $window,
        $timeout,
        $http,
        User,
        Tenant,
        Extensions,
        shellState,
        notifications,
        MessageHub,
        Shell,
        LocaleService,
      ) => ({
        restrict: "E",
        replace: true,
        link: (scope, element) => {
          let exportButton;
          scope.branding = getBrandingInfo();
          const notificationStateKey = `${scope.branding.prefix}.notifications`;
          const dialogHub = new DialogHub();
          const exportsHub = new ExportsHub();
          const DB_EXPORT_SERVICE_URL = "/services/data/export-async/";
          scope.EXPORT_BASE_URL = "/services/cms/__EXPORTS/";
          scope.ExportStatus = {
            TRIGGRED: "TRIGGRED",
            FINISHED: "FINISHED",
            FAILED: "FAILED",
            UNKNOWN: "UNKNOWN",
          };
          scope.perspectiveId = shellState.perspective.id;
          shellState.registerStateListener((data) => {
            scope.perspectiveId = data.id;
            scope.collapseMenu = false;
          });
          notifications.list = JSON.parse(
            localStorage.getItem(notificationStateKey) || "[]",
          );
          scope.notifications = notifications.list;
          notifications.registerStateListener(() => {
            scope.notifications = notifications.list;
            scope.saveNotifications();
          });
          scope.saveNotifications = () => {
            localStorage.setItem(
              notificationStateKey,
              JSON.stringify(scope.notifications),
            );
          };
          scope.exports = [];
          // The endpoint decides who may export (ADMINISTRATOR and OPERATOR), and its answer to the
          // first request is what shows the button: nobody else gets a control that cannot work.
          scope.exportsAvailable = false;
          scope.selectedNotification = "";
          scope.username = undefined;
          User.getName().then((data) => {
            scope.username = data.data;
          });
          // The tenant this request runs in, and the tenants the user could switch to - the same
          // state the Harmonia shells render in their header. Hidden on a single-tenant instance;
          // a menu only where there is another tenant to show.
          scope.tenant = { visible: false, hasMenu: false, current: {}, items: [] };
          Tenant.getState().then(
            (result) => {
              const state = result.data || {};
              const current = state.tenant || {};
              const items = Array.isArray(state.tenants) ? state.tenants : [];
              scope.tenant = {
                visible: !!state.multitenant && !!current.id,
                hasMenu: items.some((tenant) => tenant.id !== current.id),
                hostBound: state.resolutionStrategy === "SUBDOMAIN",
                current: current,
                items: items,
              };
            },
            (reject) => {
              // No chip rather than a chip that guesses; the shell works without it.
              console.error("Could not load the current tenant", reject);
            },
          );
          scope.menus = {};
          scope.systemMenus = {
            help: undefined,
            window: undefined,
          };
          scope.menu = [];
          scope.collapseMenu = false;

          Extensions.getMenus().then((response) => {
            if (response.data.length) {
              for (let i = 0; i < response.data.length; i++) {
                if (!response.data[i].systemMenu) {
                  scope.menus[response.data[i].perspectiveId] = {
                    include: response.data[i].include,
                    items: response.data[i].items,
                  };
                } else {
                  if (response.data[i].id === "help") {
                    scope.systemMenus.help = response.data[i].menu;
                  } else if (response.data[i].id === "window") {
                    scope.systemMenus.window = response.data[i].menu;
                  }
                }
              }
            }
          });

          let thresholdWidth = 0;
          const resizeObserver = new ResizeObserver((entries) => {
            if (scope.collapseMenu && element[0].offsetWidth > thresholdWidth) {
              return scope.$apply(() => (scope.collapseMenu = false));
            } else if (entries[0].contentRect.width === 0) {
              thresholdWidth = element[0].offsetWidth;
              scope.$evalAsync(() => (scope.collapseMenu = true));
            }
          });
          resizeObserver.observe(element.find("#spacer")[0]);

          scope.getLocalTime = (timestamp) =>
            new Date(timestamp).toLocaleDateString(navigator.languages, {
              hour: "numeric",
              minute: "numeric",
              day: "numeric",
              month: "numeric",
              year: "2-digit",
            });

          scope.notificationSelect = (id) => {
            scope.selectedNotification = id;
          };

          scope.notificationsPanelOpen = () => {
            scope.selectedNotification = "";
          };

          scope.clearNotifications = () => {
            notifications.list.length = 0;
            scope.saveNotifications();
          };

          scope.deleteNotification = (id) => {
            for (let i = 0; i < scope.notifications.length; i++) {
              if (scope.notifications[i].id === id) {
                scope.notifications.splice(i, 1);
                break;
              }
            }
            scope.saveNotifications();
          };

          scope.menuClick = (item) => {
            if (item.action === "openView") {
              new LayoutHub(scope.perspectiveId).openView({
                id: item.id,
                params: item.data,
              });
            } else if (item.action === "showPerspective") {
              Shell.showPerspective({ id: item.id });
            } else if (item.action === "openWindow") {
              dialogHub.showWindow({
                hasHeader: item.hasHeader,
                id: item.id,
              });
            } else if (item.action === "open") {
              $window.open(item.link, "_blank");
            } else if (item.action === "event") {
              MessageHub.postMessage({
                topic: item.data.topic,
                data: item.data.message || "",
              });
            }
          };

          scope.canMenuScroll = (items) => {
            if (items) {
              for (let i = 0; i < items.length; i++) {
                if (items[i]["items"]) return false;
              }
            }
            return true;
          };

          scope.deleteExport = (id) => {
            $http({
              method: "DELETE",
              url: DB_EXPORT_SERVICE_URL + encodeURIComponent(id),
              headers: { "X-Requested-With": "Fetch" },
            }).then(
              () => {
                for (let i = 0; i < scope.exports.length; i++) {
                  if (scope.exports[i].id === id) {
                    scope.exports.splice(i, 1);
                    break;
                  }
                }
              },
              (reject) => {
                dialogHub.showAlert({
                  type: AlertTypes.Error,
                  title: LocaleService.t(
                    "exports.error.delTitle",
                    "Could not delete export",
                  ),
                  message: LocaleService.t(
                    "unknownErrorMsg",
                    "Please check the console log for more information.",
                  ),
                });
                console.error(reject);
              },
            );
          };

          scope.deleteExports = () => {
            $http({
              method: "DELETE",
              url: DB_EXPORT_SERVICE_URL,
              headers: { "X-Requested-With": "Fetch" },
            }).then(
              () => {
                scope.exports.length = 0;
              },
              (reject) => {
                dialogHub.showAlert({
                  type: AlertTypes.Error,
                  title: LocaleService.t(
                    "exports.error.delTitle",
                    "Could not delete export",
                  ),
                  message: LocaleService.t(
                    "unknownErrorMsg",
                    "Please check the console log for more information.",
                  ),
                });
                console.error(reject);
              },
            );
          };

          scope.getExportDate = (date) => {
            return new Intl.DateTimeFormat(undefined, {
              dateStyle: "short",
              timeStyle: "short",
            }).format(new Date(date));
          };

          scope.logout = () => {
            location.replace("/logout");
          };

          // "Report an issue" (#7948): the report form lives in the Harmonia shells, so the Workbench opens
          // the application shell's Issues page with the form open, in a tab of its own.
          scope.reportIssue = () => {
            window.open("/services/web/application/index.html#/issues?report=1", "_blank", "noopener");
          };

          scope.tenantHint = () => {
            if (scope.tenant.hostBound)
              return LocaleService.t(
                "tenantOfHost",
                "The tenant is determined by the host",
              );
            if (scope.tenant.current.defaultTenant)
              return LocaleService.t(
                "defaultTenant",
                "The default tenant of this instance",
              );
            return LocaleService.t("tenant", "Tenant");
          };

          scope.switchTenant = (tenant) => {
            if (
              tenant.state !== "READY" ||
              tenant.id === scope.tenant.current.id
            )
              return;
            Tenant.select(tenant.id).then(
              () => {
                // The selection applies from the next request, and the perspective open now may
                // not exist in the other tenant: land on the shell root.
                location.replace(location.pathname);
              },
              (reject) => {
                dialogHub.showAlert({
                  type: AlertTypes.Error,
                  title: LocaleService.t("switchTenant", "Switch tenant"),
                  message:
                    (reject.data && reject.data.message) ||
                    LocaleService.t(
                      "tenantSwitchFailed",
                      "The tenant could not be switched.",
                    ),
                });
                console.error(reject);
              },
            );
          };

          scope.openTenantPicker = () => {
            location.assign("/tenant-selection.html?switch=true");
          };

          let to = 0;
          function getExports(open = true) {
            if (to) $timeout.cancel(to);
            $http({
              method: "GET",
              url: DB_EXPORT_SERVICE_URL,
              headers: { "X-Requested-With": "Fetch" },
            }).then(
              (result) => {
                scope.exportsAvailable = true;
                scope.exports.length = 0;
                scope.exports.push(...result.data.reverse());
                if (open) {
                  scope.$evalAsync(() => {
                    if (!exportButton)
                      exportButton = element[0].querySelector(`#exports`);
                    exportButton.focus();
                    exportButton.click();
                  });
                }
                if (open && !scope.exports.length) {
                  to = $timeout(() => {
                    getExports(false);
                  }, 500);
                } else {
                  for (let i = 0; i < scope.exports.length; i++) {
                    if (
                      scope.exports[i].status === scope.ExportStatus.TRIGGRED
                    ) {
                      to = $timeout(() => {
                        getExports(false);
                      }, 2000);
                      break;
                    }
                  }
                }
              },
              (reject) => {
                // A missing role is not a failure: there is nothing to list for this user (#8240).
                scope.exportsAvailable = reject.status !== 403;
                if (!scope.exportsAvailable) return;
                dialogHub.showAlert({
                  type: AlertTypes.Error,
                  title: LocaleService.t(
                    "exports.error.fetchTitle",
                    "Could not get export list",
                  ),
                  message: LocaleService.t(
                    "unknownErrorMsg",
                    "Please check the console log for more information.",
                  ),
                });
                console.error(reject);
              },
            );
          }

          LocaleService.onInit(() => {
            getExports(false);
          });

          const exportListener = exportsHub.onRefresh(() => {
            getExports(true);
          });

          scope.$on("$destroy", () => {
            exportsHub.removeMessageListener(exportListener);
          });
        },
        templateUrl: "/services/web/platform-core/ui/templates/header.html",
      }),
    )
    .directive("submenu", () => ({
      restrict: "E",
      replace: false,
      scope: {
        sublist: "<",
        menuHandler: "&",
      },
      link: (scope) => {
        scope.menuHandler = scope.menuHandler();
        scope.canSubmenuScroll = (sublistItems) => {
          for (let i = 0; i < sublistItems.length; i++) {
            if (sublistItems[i]["items"]) return false;
          }
          return true;
        };
      },
      template: `<bk-menu-item ng-repeat-start="item in sublist track by $index" ng-if="!item.items" has-separator="::item.separator" title="{{ item.translation.key | t:item.translation.options:item.label }}" ng-click="::menuHandler(item)"></bk-menu-item>
        <bk-menu-sublist ng-if="item.items" has-separator="::item.separator" title="{{ item.translation.key | t:item.translation.options:item.label }}" can-scroll="::canSubmenuScroll(item.items)" ng-repeat-end><submenu sublist="::item.items" menu-handler="::menuHandler"></submenu></bk-menu-sublist>`,
    }))
    .directive(
      "perspectiveContainer",
      (Extensions, shellState, Shell, $location, LocaleService, $window) => ({
        restrict: "E",
        transclude: true,
        replace: true,
        scope: {
          condensed: "<?", // Boolean - If the side navigation should show both icons and labels.
          config: "=?", // Object - Sidebar configuration containing perspectives and perspective groups.
        },
        link: {
          pre: (scope, element) => {
            function hasStatusBar() {
              for (
                let i = 0;
                i < element[0].parentElement.children.length;
                i++
              ) {
                if (
                  element[0].parentElement.children[i].classList.contains(
                    "statusbar",
                  ) ||
                  element[0].parentElement.children[i].tagName === "STATUS-BAR"
                ) {
                  return false;
                }
              }
              return true;
            }
            scope.noStatusbar = hasStatusBar();
          },
          post: (scope) => {
            const URLParams = new URLSearchParams(window.location.search);
            const selectedPerspectiveKey = `${getBrandingInfo().prefix}.shell.selected-perspective`;
            scope.activeId = URLParams.has("perspective")
              ? URLParams.get("perspective")
              : localStorage.getItem(selectedPerspectiveKey);
            shellState.registerStateListener((data) => {
              scope.activeId = data.id;
              saveSelectedPerspective(data.id);
            });
            function saveSelectedPerspective(id) {
              localStorage.setItem(selectedPerspectiveKey, id);
            }
            function setDefaultPerspective() {
              if (scope.config.perspectives.length) {
                const label =
                  getPerspectiveLabel(
                    scope.activeId,
                    scope.config.perspectives,
                  ) ??
                  getPerspectiveLabel(scope.activeId, scope.config.utilities);
                if (label) {
                  shellState.perspective = {
                    id: scope.activeId,
                    label: label,
                  };
                } else if (scope.config.perspectives[0].items) {
                  scope.activeId = scope.config.perspectives[0].items[0].id;
                  shellState.perspective = {
                    id: scope.config.perspectives[0].items[0].id,
                    label: scope.config.perspectives[0].items[0].label,
                  };
                  saveSelectedPerspective(
                    scope.config.perspectives[0].items[0].id,
                  );
                } else {
                  scope.activeId = scope.config.perspectives[0].id;
                  shellState.perspective = {
                    id: scope.config.perspectives[0].id,
                    label: scope.config.perspectives[0].label,
                  };
                  saveSelectedPerspective(scope.config.perspectives[0].id);
                }
              }
            }
            LocaleService.onInit(() => {
              if (!scope.config) {
                Extensions.getPerspectives().then((response) => {
                  scope.config = response.data;
                  setDefaultPerspective();
                });
              } else setDefaultPerspective();
            });
            scope.isActive = (id, groupId) => {
              if (id === scope.activeId) {
                scope.activeGroupId = groupId;
                return true;
              }
              return false;
            };
            scope.getIcon = (icon) => {
              if (icon) return icon;
              return "/services/web/resources/images/unknown.svg";
            };
            scope.switchPerspective = (
              event,
              id,
              label,
              translation,
              group,
            ) => {
              event.stopPropagation();
              // Re-clicking the already active perspective's button opens / closes its left (Projects)
              // pane instead of re-selecting it. Only the opted-in perspective (the Workbench) acts on
              // the message; for the rest it is a no-op.
              if (id === scope.activeId) {
                new LayoutHub(id).toggleLeftPane();
                return;
              }
              if (URLParams.has("perspective") || URLParams.has("continue")) {
                URLParams.delete("perspective");
                URLParams.delete("continue");
                $location.search("continue", null);
                $location.search("perspective", null);
                $location.search("view", null);
              }
              shellState.perspective = {
                id: id,
                label: translation
                  ? LocaleService.t(translation.key, translation.options, label)
                  : label,
              };
              if (group) {
                scope.$evalAsync(() => {
                  group.expanded = false;
                });
              }
            };

            function getPerspectiveLabel(pId, plist) {
              let label;
              for (let i = 0; i < plist.length; i++) {
                if (plist[i].path && plist[i].id === pId) {
                  if (plist[i].translation)
                    label = LocaleService.t(
                      plist[i].translation.key,
                      plist[i].translation["options"],
                      plist[i].label,
                    );
                  else label = plist[i].label;
                  break;
                } else if (plist[i].items) {
                  label = getPerspectiveLabel(pId, plist[i].items);
                  if (label !== undefined) break;
                }
              }
              return label;
            }

            function getNavCondensed() {
              const navCondensedKey = `${getBrandingInfo().prefix}.${shellData.id}.settings.general.nav.condensed`;
              let navCondensed = $window.localStorage.getItem(navCondensedKey);
              if (navCondensed === null) {
                navCondensed =
                  scope.condensed !== undefined ? scope.condensed : true;
                $window.localStorage.setItem(navCondensedKey, navCondensed);
              } else navCondensed = JSON.parse(navCondensed);
              return navCondensed;
            }

            scope.condensed = getNavCondensed();
            const navCondensedListener = Shell.addMessageListener({
              topic: "general.settings.navigation",
              handler: (data) => {
                if (data.setting === "condensed") {
                  scope.$evalAsync(() => {
                    scope.condensed = data.value;
                  });
                }
              },
            });

            const showPerspectiveListener = Shell.onShowPerspective((data) => {
              let label = getPerspectiveLabel(
                data.id,
                scope.config.perspectives,
              );
              if (!label)
                label = getPerspectiveLabel(data.id, scope.config.utilities);
              if (label) {
                scope.$evalAsync(() => {
                  shellState.perspective = {
                    id: data.id,
                    label: label,
                  };
                });
              }
            });

            scope.getDataParams = (params = {}) =>
              JSON.stringify({
                container: "shell",
                ...params,
              });

            scope.$on("$destroy", () => {
              Shell.removeMessageListener(showPerspectiveListener);
              if (navCondensedListener)
                Shell.removeMessageListener(navCondensedListener);
            });
          },
        },
        template: `<div class="main-container" no-statusbar="{{::noStatusbar}}">
    <bk-vertical-nav class="sidebar bk-shadow--none" condensed="condensed" can-scroll="true">
        <bk-vertical-nav-main-section aria-label="{{'aria.perspectiveNav' | t:'perspective navigation'}}">
            <bk-list aria-label="{{'aria.perspectiveList' | t:'Perspective list'}}">
                <bk-list-navigation-group-header ng-repeat-start="navItem in config.perspectives track by navItem.id" ng-if="navItem.items && navItem.items.length && (navItem.headerLabel || navItem.headerTranslation)">{{navItem.headerTranslation.key | t:navItem.headerLabel}}</bk-list-navigation-group-header>
                <bk-list-navigation-item ng-if="condensed && navItem.items && navItem.items.length" expandable="true" is-expanded="navItem.expanded">
                    <bk-list-navigation-item-icon icon-size="lg" svg-path="{{getIcon(navItem.icon)}}"></bk-list-navigation-item-icon>
                    <bk-list-navigation-item-arrow aria-label="{{'aria.expandPerGrp' | t:'expand perspective group'}}"></bk-list-navigation-item-arrow>
                    <bk-list-navigation-item-popover level="1">
                        <bk-list>
                            <bk-list-navigation-item>
                                <bk-list-navigation-item-icon icon-size="lg" svg-path="{{getIcon(navItem.icon)}}"></bk-list-navigation-item-icon>
                                <span bk-list-navigation-item-text>{{navItem.translation.key | t:navItem.translation.options:navItem.label}}</span>
                            </bk-list-navigation-item>
                        </bk-list>
                    </bk-list-navigation-item-popover>
                    <bk-list-navigation-item-popover level="2">
                        <bk-list>
                            <bk-list-navigation-item ng-repeat="navGroupItem in navItem.items track by navGroupItem.id" ng-click="switchPerspective($event, navGroupItem.id, navGroupItem.label, navGroupItem.translation, navItem)" indicated="navGroupItem.id === activeId" id="perspective-{{::navGroupItem.id}}">
                                <span bk-list-navigation-item-text>{{navGroupItem.translation.key | t:navGroupItem.translation.options:navGroupItem.label}}</span>
                                <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                            </bk-list-navigation-item>
                        </bk-list>
                    </bk-list-navigation-item-popover>
                    <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                </bk-list-navigation-item>
                <bk-list-navigation-item ng-if="!condensed && navItem.items && navItem.items.length" expandable="true" is-expanded="navItem.expanded">
                    <bk-list-navigation-item-icon icon-size="lg" svg-path="{{getIcon(navItem.icon)}}"></bk-list-navigation-item-icon>
                    <span bk-list-navigation-item-text>{{navItem.translation.key | t:navItem.translation.options:navItem.label}}</span>
                    <bk-list-navigation-item-arrow aria-label="{{'aria.expandPerGrp' | t:'expand perspective group'}}"></bk-list-navigation-item-arrow>
                    <bk-list>
                        <bk-list-navigation-item ng-repeat="navGroupItem in navItem.items track by navGroupItem.id" ng-click="switchPerspective($event, navGroupItem.id, navGroupItem.label, navGroupItem.translation)" indicated="navGroupItem.id === activeId" id="perspective-{{::navGroupItem.id}}">
                            <span bk-list-navigation-item-text>{{navGroupItem.translation.key | t:navGroupItem.translation.options:navGroupItem.label}}</span>
                            <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                        </bk-list-navigation-item>
                    </bk-list>
                    <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                </bk-list-navigation-item>
                <bk-list-navigation-group-header ng-if="!navItem.items && (navItem.headerLabel || navItem.headerTranslation)">{{navItem.headerTranslation.key | t:navItem.headerLabel}}</bk-list-navigation-group-header>
                <bk-list-navigation-item ng-repeat-end ng-if="!navItem.items" indicated="navItem.id === activeId" ng-click="switchPerspective($event, navItem.id, navItem.label, navItem.translation)" title="{{navItem.translation.key | t:navItem.translation.options:navItem.label}}" id="perspective-{{::navItem.id}}">
                    <bk-list-navigation-item-icon icon-size="lg" svg-path="{{getIcon(navItem.icon)}}"></bk-list-navigation-item-icon>
                    <span bk-list-navigation-item-text>{{navItem.translation.key | t:navItem.translation.options:navItem.label}}</span>
                    <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                </bk-list-navigation-item>
            </bk-list>
        </bk-vertical-nav-main-section>
        <bk-vertical-nav-utility-section ng-if="config.utilities.length" aria-label="{{'aria.utilityNav' | t:'utility navigation'}}">
            <bk-list>
                <bk-list-navigation-item ng-repeat="navItem in config.utilities track by navItem.id" ng-click="switchPerspective($event, navItem.id, navItem.label, navItem.translation)" title="{{navItem.translation.key | t:navItem.translation.options:navItem.label}}" indicated="navItem.id === activeId" id="u-perspective-{{::navItem.id}}">
                    <bk-list-navigation-item-icon icon-size="lg" svg-path="{{getIcon(navItem.icon)}}"></bk-list-navigation-item-icon>
                    <span bk-list-navigation-item-text>{{navItem.translation.key | t:navItem.translation.options:navItem.label}}</span>
                    <bk-list-navigation-item-indicator></bk-list-navigation-item-indicator>
                </bk-list-navigation-item>
            </bk-list>
        </bk-vertical-nav-utility-section>
    </bk-vertical-nav>
    <iframe class="bk-border--left" ng-repeat-start="perspective in config.perspectives track by perspective.id" ng-if="!perspective.items" ng-show="perspective.id === activeId" title="{{perspective.translation.key | t:perspective.translation.options:perspective.label}}" ng-src="{{::perspective.path}}" data-parameters="{{getDataParams(perspective.params)}}" loading="lazy"></iframe>
    <iframe class="bk-border--left" ng-repeat-end ng-if="perspective.items" ng-repeat="subperspective in perspective.items track by subperspective.id" ng-show="subperspective.id === activeId" title="{{subperspective.translation.key | t:subperspective.translation.options:subperspective.label}}" ng-src="{{::subperspective.path}}" data-parameters="{{getDataParams(subperspective.params)}}" loading="lazy"></iframe>
    <iframe class="bk-border--left" ng-repeat="perspective in config.utilities track by perspective.id" ng-show="perspective.id === activeId" title="{{perspective.translation.key | t:perspective.translation.options:perspective.label}}" ng-src="{{::perspective.path}}" data-parameters="{{getDataParams(perspective.params)}}" loading="lazy"></iframe>
</div>`,
      }),
    )
    .directive("notifications", (notifications) => ({
      restrict: "E",
      replace: true,
      link: (scope) => {
        const notificationHub = new NotificationHub();
        let to = 0;
        scope.notification = {
          type: "",
          title: "",
          description: "",
        };
        const onNotificationListener = notificationHub.onShow((data) => {
          scope.$evalAsync(() => {
            scope.notification.type = data.type ?? "information";
            scope.notification.title = data.title;
            scope.notification.description = data.description;
          });
          notifications.add({
            id: new Date().valueOf(),
            type: data.type ?? "information",
            title: data.title,
            description: data.description,
          });
          if (to) clearTimeout(to);
          to = setTimeout(() => {
            scope.$evalAsync(() => {
              scope.hide();
            });
          }, 4000);
          scope.clearTimeout = () => clearTimeout(to);
        });
        scope.hide = () => {
          scope.notification.type = "";
        };
        scope.$on("$destroy", () =>
          notificationHub.removeMessageListener(onNotificationListener),
        );
      },
      template: `<div ng-if="notification.type" class="notification-overlay">
            <bk-notification is-banner="true" style="width: 100%; max-width:33rem" ng-mouseenter="clearTimeout()" ng-mouseleave="hide()">
                <div bk-notification-content>
                    <div bk-notification-header>
                        <span bk-notification-icon="{{notification.type}}"></span>
                        <h4 bk-notification-title is-unread="true">{{notification.title}}</h4>
                    </div>
                    <p bk-notification-paragraph="">{{notification.description}}</p>
                </div>
                <div bk-notification-actions>
                    <bk-button aria-label="{{'close' | t:'Close'}}" state="transparent" glyph="sap-icon--decline" ng-click="hide()"></bk-button>
                </div>
            </bk-notification>
        </div>`,
    }))
    .directive("statusBar", ["$http", "$interval", ($http, $interval) => ({
      restrict: "E",
      replace: true,
      link: (scope) => {
        const statusBarHub = new StatusBarHub();
        // The platform readiness indicator (#6448): the honest answer to "did the synchronization
        // finish?", which until now meant grepping the log for "Processing synchronizers completed!".
        // Polled fast while a pass is running, slowly once booted. A publish the IDE announces is
        // polled at once and then fast for a while: its pass starts on the synchronizer's next tick
        // (every 10 s by default), so the label follows it within seconds rather than half a minute.
        const READINESS_URL = "/services/core/readiness";
        const POLL_BOOTING = 3000;
        const POLL_IDLE = 30000;
        const FAST_AFTER_PUBLISH = 20000;
        let readinessPoll = null;
        let pollingFast = false;
        let fastUntil = 0;
        scope.readiness = null;
        scope.readinessText = () => {
          const r = scope.readiness;
          if (!r) return "";
          if (r.status === "INITIALIZING" || r.status === "SYNCHRONIZING") {
            return r.pendingArtefacts > 0 ? `Synchronizing... (${r.pendingArtefacts} pending)` : "Synchronizing...";
          }
          return r.status === "READY_DEGRADED" ? `Ready - ${r.failedArtefacts} failed` : "Ready";
        };
        scope.readinessBusy = () => {
          const s = scope.readiness && scope.readiness.status;
          return s === "INITIALIZING" || s === "SYNCHRONIZING";
        };
        scope.readinessDegraded = () => scope.readiness && scope.readiness.status === "READY_DEGRADED";
        const shouldPollFast = () => scope.readinessBusy() || Date.now() < fastUntil;
        const pollReadiness = () => {
          $http.get(READINESS_URL).then(
            (response) => {
              scope.readiness = response.data;
              // Re-arm the interval when the pace should change (a pass started or finished, or the
              // time after a publish ran out).
              if (pollingFast !== shouldPollFast()) scheduleReadiness();
            },
            () => (scope.readiness = null),
          );
        };
        const scheduleReadiness = () => {
          if (readinessPoll) $interval.cancel(readinessPoll);
          pollingFast = shouldPollFast();
          readinessPoll = $interval(pollReadiness, pollingFast ? POLL_BOOTING : POLL_IDLE);
        };
        const onPublication = () => {
          fastUntil = Date.now() + FAST_AFTER_PUBLISH;
          pollReadiness();
          scheduleReadiness();
        };
        pollReadiness();
        scheduleReadiness();
        scope.busy = "";
        scope.message = "";
        scope.label = "";
        scope.error = "";
        scope.clearMessage = () => (scope.message = "");
        scope.clearError = () => (scope.error = "");
        const busyListener = statusBarHub.onBusy((text) =>
          scope.$evalAsync(() => (scope.busy = text)),
        );
        const messageListener = statusBarHub.onMessage((message) =>
          scope.$evalAsync(() => (scope.message = message)),
        );
        const errorListener = statusBarHub.onError((message) =>
          scope.$evalAsync(() => (scope.error = message)),
        );
        const labelListener = statusBarHub.onLabel((label) =>
          scope.$evalAsync(() => (scope.label = label)),
        );
        const publishedListener = statusBarHub.addMessageListener({ topic: "platform.publisher.published", handler: onPublication });
        const unpublishedListener = statusBarHub.addMessageListener({ topic: "platform.publisher.unpublished", handler: onPublication });
        scope.$on("$destroy", () => {
          statusBarHub.removeMessageListener(busyListener);
          statusBarHub.removeMessageListener(messageListener);
          statusBarHub.removeMessageListener(errorListener);
          statusBarHub.removeMessageListener(labelListener);
          statusBarHub.removeMessageListener(publishedListener);
          statusBarHub.removeMessageListener(unpublishedListener);
          if (readinessPoll) $interval.cancel(readinessPoll);
        });
      },
      template: `<div class="statusbar bk-border--top">
            <div class="statusbar-busy" ng-if="busy" title="{{ busy }}"><bk-loader contrast="true"></bk-loader><span class="statusbar--text">{{ busy }}</span></div>
            <div class="statusbar-message" ng-if="message">
                <i class="statusbar--icon sap-icon--information"></i>
                <span class="statusbar--text">{{ message }}</span>
                <i class="statusbar--icon statusbar--link sap-icon--delete" ng-click="clearMessage()"></i>
            </div>
            <div class="statusbar-error" ng-if="error">
                <i class="statusbar--icon sap-icon--message-warning"></i>
                <span class="statusbar--text">{{ error }}</span>
                <i class="statusbar--icon statusbar--link sap-icon--delete" ng-click="clearError()"></i>
            </div>
            <div class="statusbar-label" ng-if="label"><span class="statusbar--text">{{ label }}</span></div>
            <div class="statusbar-readiness" ng-if="readiness" ng-class="{ 'statusbar-readiness--degraded': readinessDegraded() }" title="{{ readinessText() }}">
                <bk-loader ng-if="readinessBusy()" contrast="true"></bk-loader>
                <i ng-if="!readinessBusy() && !readinessDegraded()" class="statusbar--icon sap-icon--sys-enter-2"></i>
                <i ng-if="readinessDegraded()" class="statusbar--icon sap-icon--alert"></i>
                <span class="statusbar--text">{{ readinessText() }}</span>
            </div>
        </div>`,
    })]);
