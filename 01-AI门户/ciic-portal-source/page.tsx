'use client';

import { useState } from 'react';
import { ChevronRight, ChevronDown, MessageSquare, Folder, Sparkles, Lightbulb, ExternalLink, Settings } from 'lucide-react';
import { MainLayout } from '@/components/layout/MainLayout';
import { Card, CardContent } from '@/components/ui/card';

export default function HelpPage() {
  const [expandedFeature, setExpandedFeature] = useState<number | null>(0);

  const features = [
    {
      title: '智能对话',
      icon: MessageSquare,
      content: '与AI进行智能对话，获取问题的答案和建议。支持多轮对话，AI会记住上下文提供更准确的回答。',
      tips: [
        '在主页输入框中输入问题，按Enter或点击发送按钮向AI提问',
        '点击加号按钮可上传本地文件或从‘我的知识’选择文件',
        '支持联网搜索，结果将显示搜索来源',
        '对话历史会自动保存，可在左侧边栏查看',
        'AI生成的文档支持下载到本地或存入‘我的知识’',
      ],
    },
    {
      title: '我的知识',
      icon: Folder,
      content: '我的知识可以存储您的文件，让AI在回答时参考这些内容。支持多种格式文件，提供三种入库方式：智能识别、保留原文、知识点提取。',
      tips: [
        '点击左侧边栏的"我的知识"进入知识管理页面',
        '点击"新增文件夹"按钮创建文件夹，可添加描述信息',
        '进入文件夹后点击"上传文件"按钮上传文件',
        '选择文件入库方式：智能识别（推荐）、保留原文或知识点提取（详情请进入文件上传页面查看',
        '处理中的文件会显示"处理中"状态，完成后变为"已上传"',
        '文件支持重命名、下载、删除操作，可批量选择和删除',
        '知识点模式可查看经过"知识点提取"处理的文件内容要点',
      ],
    },
    {
      title: 'AI创新平台及精品工具',
      icon: Sparkles,
      content: '主页展示精品工具和AI创新平台入口，点击相应卡片将跳转到相关页面。',
      tips: [
        '首页显示精品工具，点击可跳转至应用平台',
        '全部工具目前展示最近使用的四个工具和全部已上线工具',
      ],
    },
    {
      title: '设置',
      icon: Settings,
      content: '点击右上角头像，在下拉菜单中选择"设置"，可以配置全局记忆和查看仪表盘。',
      tips: [
        '全局记忆：自定义指令，向AI提供适用于所有聊天的额外说明和上下文',
        '仪表盘：查看账号下的基本使用信息，包括对话数、消息数、Token数',
      ],
    },
  ];

  const externalLinks = [
    { name: '中台', description: '企业级AI能力中台，提供模型管理、应用开发等能力' },
    { name: 'Mass', description: '模型即服务平台，提供模型部署和推理服务' },
  ];

  const faqs = [
    {
      question: '什么是入库方式？',
      answer: '智能识别：AI自动分析文件内容，选择最适合的知识整理方式，重要文件会优先保留原文。保留原文：保留文件原始内容进行知识检索，适合制度、合同等需要精准引用的资料。知识点提取：AI自动提取关键知识点，生成结构化内容，适合培训资料、业务介绍等。',
    },
    {
      question: '什么是"自动检索我的知识"？',
      answer: '开启后，AI在回答时会自动参考"我的知识"中的文件内容来辅助回答。如果只想让AI看某个特定文件，可以关闭此功能，然后在对话时通过输入框的"+"按钮手动上传目标文件。',
    },
  ];

  return (
    <MainLayout>
      <div className="w-full h-full overflow-y-auto bg-surface-container">
        <div className="max-w-4xl mx-auto py-8 px-6">
          {/* Header */}
          <div className="mb-8">
            <h1 className="text-2xl font-semibold text-on-surface mb-2">使用手册</h1>
            <p className="text-on-surface-variant">了解如何高效使用AI门户平台的各项功能</p>
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
            {/* Main Content */}
            <div className="lg:col-span-2 space-y-6">
              {/* Features Section */}
              <section>
                <h2 className="text-lg font-medium text-on-surface mb-4">功能指南</h2>
                <div className="space-y-3">
                  {features.map((feature, index) => {
                    const Icon = feature.icon;
                    return (
                      <Card key={index} className="overflow-hidden">
                        <button
                          onClick={() => setExpandedFeature(expandedFeature === index ? null : index)}
                          className="w-full flex items-center justify-between p-4 text-left hover:bg-surface-container/50 transition-colors"
                        >
                          <div className="flex items-center gap-3">
                            <div className="w-8 h-8 rounded-lg bg-primary/10 flex items-center justify-center">
                              <Icon className="w-4 h-4 text-primary" />
                            </div>
                            <span className="font-medium text-on-surface">{feature.title}</span>
                          </div>
                          {expandedFeature === index ? (
                            <ChevronDown className="w-5 h-5 text-on-surface-variant" />
                          ) : (
                            <ChevronRight className="w-5 h-5 text-on-surface-variant" />
                          )}
                        </button>
                        {expandedFeature === index && (
                          <CardContent className="pt-0">
                            <p className="text-sm text-on-surface-variant mb-3">{feature.content}</p>
                            <div className="space-y-2">
                              {feature.tips.map((tip, tipIndex) => (
                                <div key={tipIndex} className="flex items-start gap-2">
                                  <div className="w-1.5 h-1.5 rounded-full bg-primary mt-1.5 flex-shrink-0" />
                                  <span className="text-sm text-on-surface">{tip}</span>
                                </div>
                              ))}
                            </div>
                          </CardContent>
                        )}
                      </Card>
                    );
                  })}
                </div>
              </section>

              {/* External Links Section */}
              <section>
                <h2 className="text-lg font-medium text-on-surface mb-4">外部链接</h2>
                <div className="space-y-3">
                  {externalLinks.map((link, index) => (
                    <Card key={index}>
                      <CardContent className="p-4">
                        <div className="flex items-center justify-between">
                          <div className="flex items-center gap-3">
                            <div className="w-8 h-8 rounded-lg bg-surface-container flex items-center justify-center">
                              <ExternalLink className="w-4 h-4 text-on-surface-variant" />
                            </div>
                            <div>
                              <span className="font-medium text-on-surface">{link.name}</span>
                              <p className="text-sm text-on-surface-variant mt-0.5">{link.description}</p>
                            </div>
                          </div>
                          <ExternalLink className="w-4 h-4 text-on-surface-variant" />
                        </div>
                      </CardContent>
                    </Card>
                  ))}
                </div>
              </section>

              {/* FAQ Section */}
              <section>
                <h2 className="text-lg font-medium text-on-surface mb-4">常见问题</h2>
                <div className="space-y-3">
                  {faqs.map((faq, index) => (
                    <Card key={index}>
                      <button
                        onClick={() => setExpandedFeature(expandedFeature === index + 100 ? null : index + 100)}
                        className="w-full flex items-center justify-between p-4 text-left hover:bg-surface-container/50 transition-colors"
                      >
                        <div className="flex items-center gap-3">
                          {expandedFeature === index + 100 ? (
                            <ChevronDown className="w-4 h-4 text-primary" />
                          ) : (
                            <ChevronRight className="w-4 h-4 text-on-surface-variant" />
                          )}
                          <span className="text-sm font-medium text-on-surface">{faq.question}</span>
                        </div>
                      </button>
                      {expandedFeature === index + 100 && (
                        <div className="px-4 pb-4 pt-0">
                          <p className="text-sm text-on-surface-variant ml-7">{faq.answer}</p>
                        </div>
                      )}
                    </Card>
                  ))}
                </div>
              </section>
            </div>

            {/* Sidebar */}
            <div className="space-y-6">
              {/* Quick Tips */}
              <Card>
                <CardContent className="p-4">
                  <div className="flex items-center gap-2 mb-3">
                    <Lightbulb className="w-4 h-4 text-amber-500" />
                    <h3 className="font-medium text-on-surface">使用技巧</h3>
                  </div>
                  <ul className="space-y-2.5 text-sm text-on-surface-variant">
                    <li className="flex items-start gap-2">
                      <span className="text-primary mt-0.5">•</span>
                      <span>拖拽文件到输入框可直接上传</span>
                    </li>
                    <li className="flex items-start gap-2">
                      <span className="text-primary mt-0.5">•</span>
                      <span>右键点击左侧对话可快速删除或重命名</span>
                    </li>
                    <li className="flex items-start gap-2">
                      <span className="text-primary mt-0.5">•</span>
                      <span>按 <kbd className="px-1.5 py-0.5 bg-surface-container rounded text-xs text-on-surface">Esc</kbd> 键可快速关闭弹窗</span>
                    </li>
                    <li className="flex items-start gap-2">
                      <span className="text-primary mt-0.5">•</span>
                      <span>使用搜索框快速查找历史对话和我的知识文件</span>
                    </li>
                  </ul>
                </CardContent>
              </Card>

              {/* Contact Support */}
              <Card>
                <CardContent className="p-4">
                  <h3 className="font-medium text-on-surface mb-2">需要帮助？</h3>
                  <p className="text-sm text-on-surface-variant mb-3">
                    如果您在使用过程中遇到问题，可以点击头像下拉菜单中的"帮助与反馈"提交反馈。
                  </p>
                </CardContent>
              </Card>
            </div>
          </div>
        </div>
      </div>
    </MainLayout>
  );
}
